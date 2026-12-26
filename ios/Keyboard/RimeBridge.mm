#import "RimeBridge.h"

#include <rime_api.h>
#include <cstring>
#include <string>

// 静态链接 librime-static.xcframework 时，显式调用 librime 1.18.0 提供的模块依赖声明函数
// （C++ linkage，定义于 rime_api.cc），防止 Release 模式下 ld64 的 -dead_strip
// 裁掉 core/dict/gears/levers 以及 lua/octagram/predict 等插件的静态构造函数。
void rime_declare_module_dependencies();

static void IfboardForceLinkRimeModules(void) {
    rime_declare_module_dependencies();
}

@interface RimeCandidateItem ()
- (instancetype)initWithText:(NSString *)text
                     comment:(nullable NSString *)comment
                       index:(NSUInteger)index;
@end

@implementation RimeCandidateItem
- (instancetype)initWithText:(NSString *)text
                     comment:(nullable NSString *)comment
                       index:(NSUInteger)index {
    self = [super init];
    if (self) {
        _text = [text copy];
        _comment = [comment copy];
        _index = index;
    }
    return self;
}
@end

@interface RimeCandidatePage ()
- (instancetype)initWithItems:(NSArray<RimeCandidateItem *> *)items
                       pageNo:(NSInteger)pageNo
                     pageSize:(NSInteger)pageSize
             highlightedIndex:(NSInteger)highlightedIndex
                   isLastPage:(BOOL)isLastPage;
@end

@implementation RimeCandidatePage
- (instancetype)initWithItems:(NSArray<RimeCandidateItem *> *)items
                       pageNo:(NSInteger)pageNo
                     pageSize:(NSInteger)pageSize
             highlightedIndex:(NSInteger)highlightedIndex
                   isLastPage:(BOOL)isLastPage {
    self = [super init];
    if (self) {
        _items = [items copy];
        _pageNo = pageNo;
        _pageSize = pageSize;
        _highlightedIndex = highlightedIndex;
        _isLastPage = isLastPage;
    }
    return self;
}
@end

@interface RimeStateSnapshot ()
- (instancetype)initWithHandled:(BOOL)handled
                     commitText:(nullable NSString *)commitText
                    isComposing:(BOOL)isComposing
                        preedit:(nullable NSString *)preedit
                     candidates:(NSArray<RimeCandidateItem *> *)candidates
              hasMoreCandidates:(BOOL)hasMoreCandidates;
@end

@interface RimeStateSnapshot ()
@property (nonatomic, readwrite) NSUInteger caret;
@end

@implementation RimeStateSnapshot
- (instancetype)initWithHandled:(BOOL)handled
                     commitText:(nullable NSString *)commitText
                    isComposing:(BOOL)isComposing
                        preedit:(nullable NSString *)preedit
                     candidates:(NSArray<RimeCandidateItem *> *)candidates
              hasMoreCandidates:(BOOL)hasMoreCandidates {
    self = [super init];
    if (self) {
        _handled = handled;
        _commitText = [commitText copy];
        _isComposing = isComposing;
        _preedit = [preedit copy];
        _caret = preedit.length;
        _candidates = [candidates copy];
        _hasMoreCandidates = hasMoreCandidates;
    }
    return self;
}
@end

static void IfboardRimeNotificationHandler(void *context_object,
                                           RimeSessionId session_id,
                                           const char *message_type,
                                           const char *message_value) {
    // 键盘扩展内不响应重新部署通知，仅留作诊断日志钩子
    (void)context_object;
    (void)session_id;
    (void)message_type;
    (void)message_value;
}

@implementation RimeBridge {
    NSRecursiveLock *_lock;
    RimeApi *_api;
    RimeSessionId _sessionId;
    BOOL _setupCompleted;
    BOOL _engineInitialized;
    BOOL _hasPendingUserDictChanges;
    CFAbsoluteTime _lastFlushTime;
    std::string _sharedDir;
    std::string _userDir;
    std::string _prebuiltDir;
    std::string _stagingDir;
    // 想要的方案与开关：会话重建（词库同步会清掉全部会话）后照着恢复
    NSString *_wantedSchema;
    NSMutableDictionary<NSString *, NSNumber *> *_wantedOptions;
}

+ (instancetype)sharedInstance {
    static RimeBridge *instance = nil;
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        instance = [[RimeBridge alloc] init];
    });
    return instance;
}

- (instancetype)init {
    self = [super init];
    if (self) {
        _lock = [[NSRecursiveLock alloc] init];
        _api = rime_get_api();
        _sessionId = 0;
        _setupCompleted = NO;
        _engineInitialized = NO;
        _hasPendingUserDictChanges = NO;
        _lastFlushTime = 0;
        _wantedOptions = [NSMutableDictionary dictionary];
    }
    return self;
}

- (BOOL)isReady {
    [_lock lock];
    BOOL ready = (_api != NULL && _engineInitialized && _sessionId != 0 && _api->find_session(_sessionId));
    [_lock unlock];
    return ready;
}

- (BOOL)ensureSessionLocked {
    if (!_api || !_engineInitialized) {
        return NO;
    }
    if (_sessionId != 0 && _api->find_session(_sessionId)) {
        return YES;
    }
    [self rememberWantedSchemaLocked];
    _sessionId = _api->create_session();
    if (_sessionId == 0) {
        return NO;
    }
    [self applyWantedLocked];
    return YES;
}

/// 新会话一建立，librime 就会加载「上次用的方案」（没有记录时是列表里第一个）。
/// 先把想要的方案写进去，双拼用户就不会先加载一遍全拼再换成双拼
- (void)rememberWantedSchemaLocked {
    if (_wantedSchema.length == 0
        || !RIME_API_AVAILABLE(_api, user_config_open)
        || !RIME_API_AVAILABLE(_api, config_set_string)) {
        return;
    }
    static const char *const kKey = "var/previously_selected_schema";
    RimeConfig config = {0};
    if (!_api->user_config_open("user", &config)) {
        return;
    }
    char saved[128] = {0};
    BOOL same = _api->config_get_string(&config, kKey, saved, sizeof(saved))
        && strcmp(saved, _wantedSchema.UTF8String) == 0;
    if (!same) {
        _api->config_set_string(&config, kKey, _wantedSchema.UTF8String);
    }
    _api->config_close(&config);
}

/// 让当前会话与想要的方案、开关一致；已经一致的部分不动
- (void)applyWantedLocked {
    if (_wantedSchema.length > 0) {
        char current[128] = {0};
        BOOL same = _api->get_current_schema(_sessionId, current, sizeof(current))
            && strcmp(current, _wantedSchema.UTF8String) == 0;
        if (!same) {
            _api->clear_composition(_sessionId);
            _api->select_schema(_sessionId, _wantedSchema.UTF8String);
        }
    }
    for (NSString *name in _wantedOptions) {
        Bool want = _wantedOptions[name].boolValue ? True : False;
        if ((_api->get_option(_sessionId, name.UTF8String) ? True : False) != want) {
            _api->set_option(_sessionId, name.UTF8String, want);
        }
    }
}

- (void)configureSchema:(NSString *)schemaId options:(NSDictionary<NSString *, NSNumber *> *)options {
    [_lock lock];
    @try {
        if (schemaId.length > 0) {
            _wantedSchema = [schemaId copy];
        }
        [_wantedOptions addEntriesFromDictionary:options];
        if (_api && _engineInitialized && _sessionId != 0 && _api->find_session(_sessionId)) {
            [self applyWantedLocked];
        }
    } @finally {
        [_lock unlock];
    }
}

- (void)settleUserWords {
    [_lock lock];
    @try {
        if (!_api || !_engineInitialized || _sessionId == 0 || !_api->find_session(_sessionId)) {
            return;
        }
        _api->clear_composition(_sessionId);
        // librime 把最近一次学到的词先攒在事务里，等下一个「没人处理的键」才真正写盘；
        // 键盘收起后进程随时会被系统结束，所以补一个没有任何作用的 F35，让它现在就写
        _api->process_key(_sessionId, 0xffe0, 0);
    } @finally {
        [_lock unlock];
    }
}

- (BOOL)hasPendingUserDictChanges {
    [_lock lock];
    BOOL pending = _hasPendingUserDictChanges;
    [_lock unlock];
    return pending;
}

- (BOOL)startWithSharedDataDir:(NSString *)sharedDataDir
                   userDataDir:(NSString *)userDataDir {
    [_lock lock];
    @try {
        if (!_api) {
            return NO;
        }

        if (!_engineInitialized) {
            // 确保用户目录存在
            [[NSFileManager defaultManager] createDirectoryAtPath:userDataDir
                                      withIntermediateDirectories:YES
                                                       attributes:nil
                                                            error:nil];

            NSString *prebuiltPath = [sharedDataDir stringByAppendingPathComponent:@"build"];
            _sharedDir = sharedDataDir.UTF8String ?: "";
            _userDir = userDataDir.UTF8String ?: "";
            _prebuiltDir = prebuiltPath.UTF8String ?: "";

            // 预编译的 build 目录必须存在；不在键盘扩展内触发部署
            BOOL isDir = NO;
            if (![[NSFileManager defaultManager] fileExistsAtPath:prebuiltPath isDirectory:&isDir] || !isDir) {
                NSLog(@"[RimeBridge] Missing prebuilt data dir: %@", prebuiltPath);
                return NO;
            }

            RIME_STRUCT(RimeTraits, traits);
            traits.shared_data_dir = _sharedDir.c_str();
            traits.user_data_dir = _userDir.c_str();
            traits.prebuilt_data_dir = _prebuiltDir.c_str();
            // 引擎先看 staging_dir，没有的再看 prebuilt_data_dir：万象只带自己的词典文件，其余共用 build。
            // 平时两个都指向 build，避免扩展读取不到或尝试重新部署
            _stagingDir = _prebuiltDir;
            if (_overlayDirName.length > 0) {
                NSString *overlay = [sharedDataDir stringByAppendingPathComponent:_overlayDirName];
                if ([[NSFileManager defaultManager] fileExistsAtPath:overlay]) {
                    _stagingDir = overlay.UTF8String;
                }
            }
            traits.staging_dir = _stagingDir.c_str();
            traits.distribution_name = "Ifboard";
            traits.distribution_code_name = "Ifboard";
            traits.distribution_version = "0.7.0";
            traits.app_name = "rime.ifboard";
            traits.log_dir = "";
            traits.min_log_level = 2; // ERROR

            // RimeSetup 在同一进程生命周期内只能调用一次，防止 finalize 后重启触发重复初始化崩溃
            if (!_setupCompleted) {
                IfboardForceLinkRimeModules();
                _api->setup(&traits);
                _setupCompleted = YES;
            }
            _api->set_notification_handler(IfboardRimeNotificationHandler, NULL);
            _api->initialize(&traits);
            // 加载 levers 部署模块（注册 installation_update / user_dict_sync 等任务），不会自动触发全量词典编译
            _api->deployer_initialize(&traits);

            // 严禁在键盘扩展内调用 start_maintenance / deploy；
            // 如因任何原因检测到维护模式，跳过部署等待，避免 OOM 崩溃。
            if (_api->is_maintenance_mode()) {
                NSLog(@"[RimeBridge] Engine reported maintenance mode; skipping deployment in extension.");
            }

            _engineInitialized = YES;
        }

        return [self ensureSessionLocked];
    } @finally {
        [_lock unlock];
    }
}

- (BOOL)restartWithSharedDataDir:(NSString *)sharedDataDir
                     userDataDir:(NSString *)userDataDir {
    [_lock lock];
    @try {
        [self shutdown];
        return [self startWithSharedDataDir:sharedDataDir userDataDir:userDataDir];
    } @finally {
        [_lock unlock];
    }
}

- (void)removeStaleTempUserDbLocked {
    if (_userDir.empty()) { return; }
    NSString *userDirPath = [NSString stringWithUTF8String:_userDir.c_str()];
    if (userDirPath.length == 0) { return; }
    NSString *tempDb = [userDirPath stringByAppendingPathComponent:@".temp.userdb"];
    NSFileManager *fm = [NSFileManager defaultManager];
    if ([fm fileExistsAtPath:tempDb]) {
        [fm removeItemAtPath:tempDb error:nil];
    }
}

- (BOOL)syncUserData {
    [_lock lock];
    @try {
        if (!_api || !_engineInitialized) {
            return NO;
        }
        [self removeStaleTempUserDbLocked];

        // 记住当前方案，清理组字，避免同步时会话状态干扰
        NSString *savedSchema = nil;
        if (_sessionId != 0 && _api->find_session(_sessionId)) {
            char buffer[128] = {0};
            if (_api->get_current_schema(_sessionId, buffer, sizeof(buffer)) && buffer[0] != '\0') {
                savedSchema = [NSString stringWithUTF8String:buffer];
            }
            _api->clear_composition(_sessionId);
        }

        BOOL ok = _api->sync_user_data() ? YES : NO;
        // librime 的 sync_user_data 在维护线程执行，必须等待维护线程完成后快照文件才落盘完整
        if (RIME_API_AVAILABLE(_api, join_maintenance_thread)) {
            _api->join_maintenance_thread();
        }
        [self removeStaleTempUserDbLocked];

        if (ok) {
            _hasPendingUserDictChanges = NO;
            _lastFlushTime = CFAbsoluteTimeGetCurrent();
        }

        // 确保会话可用并恢复同步前的输入方案
        if ([self ensureSessionLocked] && savedSchema.length > 0) {
            _api->select_schema(_sessionId, savedSchema.UTF8String);
        }
        return ok;
    } @finally {
        [_lock unlock];
    }
}

- (BOOL)flushUserDataOnDismissWithMinInterval:(NSTimeInterval)minInterval {
    [_lock lock];
    @try {
        if (!_api || !_engineInitialized) {
            return NO;
        }
        if (!_hasPendingUserDictChanges) {
            return YES;
        }
        CFAbsoluteTime now = CFAbsoluteTimeGetCurrent();
        if (minInterval > 0 && _lastFlushTime > 0 && (now - _lastFlushTime) < minInterval) {
            // 距上次快照时间尚短：LevelDB WAL 已实时写入，此处清理过期会话避免冗余 IO
            if (RIME_API_AVAILABLE(_api, cleanup_stale_sessions)) {
                _api->cleanup_stale_sessions();
            }
            return YES;
        }
        return [self syncUserData];
    } @finally {
        [_lock unlock];
    }
}

- (BOOL)processKey:(int)keycode mask:(int)mask {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return NO;
        }
        return _api->process_key(_sessionId, keycode, mask) ? YES : NO;
    } @finally {
        [_lock unlock];
    }
}

/// 内部已持锁时采集完整状态快照：1 次 get_commit + 1 次 get_status +（仅组字时）1 次 get_context 与首批候选遍历
- (RimeStateSnapshot *)collectSnapshotLockedWithHandled:(BOOL)handled
                                         candidateLimit:(NSUInteger)limit {
    NSString *commitText = nil;
    RIME_STRUCT(RimeCommit, commit);
    if (_api->get_commit(_sessionId, &commit)) {
        if (commit.text != NULL && commit.text[0] != '\0') {
            commitText = [NSString stringWithUTF8String:commit.text];
            _hasPendingUserDictChanges = YES;
        }
        _api->free_commit(&commit);
    }

    BOOL composing = NO;
    RIME_STRUCT(RimeStatus, status);
    if (_api->get_status(_sessionId, &status)) {
        composing = status.is_composing ? YES : NO;
        _api->free_status(&status);
    }

    NSString *preedit = nil;
    NSUInteger caret = NSNotFound;
    NSMutableArray<RimeCandidateItem *> *candidates = nil;
    BOOL hasMore = NO;

    if (composing) {
        RIME_STRUCT(RimeContext, context);
        if (_api->get_context(_sessionId, &context)) {
            if (context.composition.length > 0 && context.composition.preedit != NULL) {
                preedit = [NSString stringWithUTF8String:context.composition.preedit];
                int at = context.composition.cursor_pos; // 字节
                if (at >= 0 && at < context.composition.length) {
                    caret = [[NSString alloc] initWithBytes:context.composition.preedit length:(NSUInteger)at encoding:NSUTF8StringEncoding].length;
                }
            }
            _api->free_context(&context);
        }
        if (preedit.length == 0 && RIME_API_AVAILABLE(_api, get_input)) {
            const char *raw = _api->get_input(_sessionId);
            if (raw != NULL && raw[0] != '\0') {
                preedit = [NSString stringWithUTF8String:raw];
            }
        }

        if (limit > 0 && RIME_API_AVAILABLE(_api, candidate_list_from_index)) {
            RimeCandidateListIterator iter = {0};
            if (_api->candidate_list_from_index(_sessionId, &iter, 0)) {
                candidates = [NSMutableArray arrayWithCapacity:limit];
                NSUInteger count = 0;
                while (_api->candidate_list_next(&iter)) {
                    if (count >= limit) {
                        hasMore = YES;
                        break;
                    }
                    NSString *text = iter.candidate.text ? [NSString stringWithUTF8String:iter.candidate.text] : @"";
                    NSString *comment = (iter.candidate.comment && iter.candidate.comment[0] != '\0')
                        ? [NSString stringWithUTF8String:iter.candidate.comment]
                        : nil;
                    [candidates addObject:[[RimeCandidateItem alloc] initWithText:text
                                                                          comment:comment
                                                                            index:(NSUInteger)iter.index]];
                    count++;
                }
                _api->candidate_list_end(&iter);
            }
        }
    }

    RimeStateSnapshot *snapshot = [[RimeStateSnapshot alloc] initWithHandled:handled
                                                                  commitText:commitText
                                                                 isComposing:composing
                                                                     preedit:preedit
                                                                  candidates:candidates ?: @[]
                                                           hasMoreCandidates:hasMore];
    if (caret < snapshot.caret) snapshot.caret = caret;
    return snapshot;
}

- (void)moveCaretBy:(NSInteger)delta {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) return;
        if (!RIME_API_AVAILABLE(_api, get_caret_pos) || !RIME_API_AVAILABLE(_api, set_caret_pos) || !RIME_API_AVAILABLE(_api, get_input)) return;
        const char *input = _api->get_input(_sessionId);
        NSInteger length = input ? (NSInteger)strlen(input) : 0;
        if (length == 0) return;
        NSInteger now = (NSInteger)_api->get_caret_pos(_sessionId);
        NSInteger target = MIN(MAX(now + delta, 1), length);
        if (target != now) _api->set_caret_pos(_sessionId, (size_t)target);
    } @finally {
        [_lock unlock];
    }
}

- (RimeStateSnapshot *)processKey:(int)keycode mask:(int)mask candidateLimit:(NSUInteger)limit {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return [[RimeStateSnapshot alloc] initWithHandled:NO commitText:nil isComposing:NO preedit:nil candidates:@[] hasMoreCandidates:NO];
        }
        BOOL handled = _api->process_key(_sessionId, keycode, mask) ? YES : NO;
        return [self collectSnapshotLockedWithHandled:handled candidateLimit:limit];
    } @finally {
        [_lock unlock];
    }
}

- (RimeStateSnapshot *)selectCandidateAtIndex:(NSUInteger)index candidateLimit:(NSUInteger)limit {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return [[RimeStateSnapshot alloc] initWithHandled:NO commitText:nil isComposing:NO preedit:nil candidates:@[] hasMoreCandidates:NO];
        }
        BOOL ok = NO;
        if (RIME_API_AVAILABLE(_api, select_candidate)) {
            ok = _api->select_candidate(_sessionId, (size_t)index) ? YES : NO;
        } else {
            ok = _api->select_candidate_on_current_page(_sessionId, (size_t)index) ? YES : NO;
        }
        if (ok) {
            _hasPendingUserDictChanges = YES;
        }
        return [self collectSnapshotLockedWithHandled:ok candidateLimit:limit];
    } @finally {
        [_lock unlock];
    }
}

- (RimeStateSnapshot *)deleteCandidateAtIndex:(NSUInteger)index candidateLimit:(NSUInteger)limit {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return [[RimeStateSnapshot alloc] initWithHandled:NO commitText:nil isComposing:NO preedit:nil candidates:@[] hasMoreCandidates:NO];
        }
        BOOL ok = NO;
        if (RIME_API_AVAILABLE(_api, delete_candidate)) {
            ok = _api->delete_candidate(_sessionId, (size_t)index) ? YES : NO;
        } else if (RIME_API_AVAILABLE(_api, delete_candidate_on_current_page)) {
            ok = _api->delete_candidate_on_current_page(_sessionId, (size_t)index) ? YES : NO;
        }
        if (ok) {
            _hasPendingUserDictChanges = YES;
        }
        return [self collectSnapshotLockedWithHandled:ok candidateLimit:limit];
    } @finally {
        [_lock unlock];
    }
}

- (RimeStateSnapshot *)stateSnapshotWithCandidateLimit:(NSUInteger)limit {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return [[RimeStateSnapshot alloc] initWithHandled:NO commitText:nil isComposing:NO preedit:nil candidates:@[] hasMoreCandidates:NO];
        }
        return [self collectSnapshotLockedWithHandled:YES candidateLimit:limit];
    } @finally {
        [_lock unlock];
    }
}

- (nullable NSString *)preedit {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return nil;
        }
        RIME_STRUCT(RimeContext, context);
        NSString *result = nil;
        if (_api->get_context(_sessionId, &context)) {
            if (context.composition.length > 0 && context.composition.preedit != NULL) {
                result = [NSString stringWithUTF8String:context.composition.preedit];
            }
            _api->free_context(&context);
        }
        return result;
    } @finally {
        [_lock unlock];
    }
}

- (nullable NSString *)rawInput {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return nil;
        }
        if (!RIME_API_AVAILABLE(_api, get_input)) {
            return nil;
        }
        const char *input = _api->get_input(_sessionId);
        if (!input || input[0] == '\0') {
            return nil;
        }
        return [NSString stringWithUTF8String:input];
    } @finally {
        [_lock unlock];
    }
}

- (nullable NSString *)commitTextPreview {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return nil;
        }
        RIME_STRUCT(RimeContext, context);
        NSString *result = nil;
        if (_api->get_context(_sessionId, &context)) {
            if (context.commit_text_preview != NULL && context.commit_text_preview[0] != '\0') {
                result = [NSString stringWithUTF8String:context.commit_text_preview];
            }
            _api->free_context(&context);
        }
        return result;
    } @finally {
        [_lock unlock];
    }
}

- (nullable RimeCandidatePage *)currentCandidatePage {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return nil;
        }
        RIME_STRUCT(RimeContext, context);
        if (!_api->get_context(_sessionId, &context)) {
            return nil;
        }

        NSMutableArray<RimeCandidateItem *> *items = [NSMutableArray arrayWithCapacity:(NSUInteger)MAX(0, context.menu.num_candidates)];
        NSInteger pageNo = context.menu.page_no;
        NSInteger pageSize = context.menu.page_size;
        NSUInteger baseIndex = (pageNo >= 0 && pageSize > 0) ? (NSUInteger)(pageNo * pageSize) : 0;

        for (int i = 0; i < context.menu.num_candidates; ++i) {
            const RimeCandidate &cand = context.menu.candidates[i];
            NSString *text = cand.text ? [NSString stringWithUTF8String:cand.text] : @"";
            NSString *comment = (cand.comment && cand.comment[0] != '\0')
                ? [NSString stringWithUTF8String:cand.comment]
                : nil;
            [items addObject:[[RimeCandidateItem alloc] initWithText:text
                                                             comment:comment
                                                               index:baseIndex + (NSUInteger)i]];
        }

        RimeCandidatePage *page = [[RimeCandidatePage alloc] initWithItems:items
                                                                    pageNo:pageNo
                                                                  pageSize:pageSize
                                                          highlightedIndex:context.menu.highlighted_candidate_index
                                                                isLastPage:context.menu.is_last_page ? YES : NO];
        _api->free_context(&context);
        return page;
    } @finally {
        [_lock unlock];
    }
}

- (NSArray<RimeCandidateItem *> *)candidatesFromIndex:(NSUInteger)startIndex
                                                limit:(NSUInteger)limit
                                              hasMore:(BOOL * _Nullable)hasMore {
    [_lock lock];
    @try {
        if (hasMore) {
            *hasMore = NO;
        }
        if (limit == 0 || ![self ensureSessionLocked]) {
            return @[];
        }
        if (!RIME_API_AVAILABLE(_api, candidate_list_from_index)) {
            RimeCandidatePage *page = [self currentCandidatePage];
            return page ? page.items : @[];
        }

        RimeCandidateListIterator iter = {0};
        if (!_api->candidate_list_from_index(_sessionId, &iter, (int)startIndex)) {
            return @[];
        }

        NSMutableArray<RimeCandidateItem *> *results = [NSMutableArray arrayWithCapacity:limit];
        NSUInteger count = 0;
        while (_api->candidate_list_next(&iter)) {
            if (count >= limit) {
                if (hasMore) {
                    *hasMore = YES;
                }
                break;
            }
            NSString *text = iter.candidate.text ? [NSString stringWithUTF8String:iter.candidate.text] : @"";
            NSString *comment = (iter.candidate.comment && iter.candidate.comment[0] != '\0')
                ? [NSString stringWithUTF8String:iter.candidate.comment]
                : nil;
            [results addObject:[[RimeCandidateItem alloc] initWithText:text
                                                               comment:comment
                                                                 index:(NSUInteger)iter.index]];
            count++;
        }
        _api->candidate_list_end(&iter);
        return results;
    } @finally {
        [_lock unlock];
    }
}

- (BOOL)commitComposition {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return NO;
        }
        return _api->commit_composition(_sessionId) ? YES : NO;
    } @finally {
        [_lock unlock];
    }
}

- (void)clearComposition {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return;
        }
        _api->clear_composition(_sessionId);
    } @finally {
        [_lock unlock];
    }
}

- (nullable NSString *)currentSchemaId {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked]) {
            return nil;
        }
        char buffer[128] = {0};
        if (_api->get_current_schema(_sessionId, buffer, sizeof(buffer))) {
            return [NSString stringWithUTF8String:buffer];
        }
        return nil;
    } @finally {
        [_lock unlock];
    }
}

- (BOOL)selectSchema:(NSString *)schemaId {
    [_lock lock];
    @try {
        if (schemaId.length == 0) {
            return NO;
        }
        _wantedSchema = [schemaId copy];
        if (![self ensureSessionLocked]) {
            return NO;
        }
        char current[128] = {0};
        if (_api->get_current_schema(_sessionId, current, sizeof(current))
            && strcmp(current, schemaId.UTF8String) == 0) {
            return YES;
        }
        return _api->select_schema(_sessionId, schemaId.UTF8String) ? YES : NO;
    } @finally {
        [_lock unlock];
    }
}

- (void)setOption:(NSString *)option value:(BOOL)value {
    [_lock lock];
    @try {
        if (option.length == 0) {
            return;
        }
        _wantedOptions[option] = @(value);
        if (![self ensureSessionLocked]) {
            return;
        }
        _api->set_option(_sessionId, option.UTF8String, value ? True : False);
    } @finally {
        [_lock unlock];
    }
}

- (BOOL)getOption:(NSString *)option {
    [_lock lock];
    @try {
        if (![self ensureSessionLocked] || option.length == 0) {
            return NO;
        }
        return _api->get_option(_sessionId, option.UTF8String) ? YES : NO;
    } @finally {
        [_lock unlock];
    }
}

- (void)shutdown {
    [_lock lock];
    @try {
        if (_api) {
            if (_sessionId != 0) {
                _api->destroy_session(_sessionId);
                _sessionId = 0;
            }
            if (_engineInitialized) {
                _api->finalize();
                _engineInitialized = NO;
            }
        }
    } @finally {
        [_lock unlock];
    }
}

@end
