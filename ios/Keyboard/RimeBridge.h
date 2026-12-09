#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// 单条候选词模型
@interface RimeCandidateItem : NSObject
@property (nonatomic, readonly, copy) NSString *text;
@property (nonatomic, readonly, copy, nullable) NSString *comment;
@property (nonatomic, readonly) NSUInteger index;
@end

/// 当前页候选集合（支持翻页）
@interface RimeCandidatePage : NSObject
@property (nonatomic, readonly, copy) NSArray<RimeCandidateItem *> *items;
@property (nonatomic, readonly) NSInteger pageNo;
@property (nonatomic, readonly) NSInteger pageSize;
@property (nonatomic, readonly) NSInteger highlightedIndex;
@property (nonatomic, readonly) BOOL isLastPage;
@end

/// 单次锁内批量采集的 Rime 状态快照（减少每键 5~7 次锁竞争与重复 get_context/get_status 调用）
@interface RimeStateSnapshot : NSObject
@property (nonatomic, readonly) BOOL handled;
@property (nonatomic, readonly, copy, nullable) NSString *commitText;
@property (nonatomic, readonly) BOOL isComposing;
@property (nonatomic, readonly, copy, nullable) NSString *preedit;
@property (nonatomic, readonly, copy) NSArray<RimeCandidateItem *> *candidates;
@property (nonatomic, readonly) BOOL hasMoreCandidates;
@end

/// Objective-C++ 桥接层，封装 librime C API 供 Swift 键盘扩展调用。
/// 键盘扩展内存极小，初始化仅加载预编译的 sharedDataDir/build，不在扩展内触发部署。
@interface RimeBridge : NSObject

+ (instancetype)sharedInstance;

/// 初始化 Rime 引擎并建立会话（幂等；若引擎已初始化则仅确保会话有效）
- (BOOL)startWithSharedDataDir:(NSString *)sharedDataDir
                   userDataDir:(NSString *)userDataDir;

/// 引擎和会话是否已就绪
@property (nonatomic, readonly) BOOL isReady;

/// 自上次同步/落盘以来是否有用户选词或上屏写入（用于收起键盘时按需刷新）
@property (nonatomic, readonly) BOOL hasPendingUserDictChanges;

/// 重新启动 Rime 引擎并建立会话（同步合并词库或更新自定义短语后生效）
- (BOOL)restartWithSharedDataDir:(NSString *)sharedDataDir
                     userDataDir:(NSString *)userDataDir;

/// 执行 librime 用户词库同步（导出本机 .userdb.txt 并合并 sync/ 下其他设备快照），同步等待维护线程结束
- (BOOL)syncUserData;

/// 键盘收起时调用：确保用户词频安全落盘（按需执行同步快照，避免 Jetsam 强杀丢数据）
- (BOOL)flushUserDataOnDismissWithMinInterval:(NSTimeInterval)minInterval;

/// 处理按键（X11 keysym + modifier mask），返回 Rime 是否消费了该按键
- (BOOL)processKey:(int)keycode mask:(int)mask;

/// 单锁原子化处理按键并立刻返回状态快照（提交文本、组字态、preedit 与首批候选），消除每键多次锁与 C++ 重复查询
- (RimeStateSnapshot *)processKey:(int)keycode mask:(int)mask candidateLimit:(NSUInteger)limit;

/// 单锁原子化选词并立刻返回最新状态快照
- (RimeStateSnapshot *)selectCandidateAtIndex:(NSUInteger)index candidateLimit:(NSUInteger)limit;

/// 单锁原子化删除/忘记指定全局索引的用户词候选，并立刻返回最新状态快照（对齐安卓长按候选删词）
- (RimeStateSnapshot *)deleteCandidateAtIndex:(NSUInteger)index candidateLimit:(NSUInteger)limit;

/// 单锁原子化采集当前状态快照
- (RimeStateSnapshot *)stateSnapshotWithCandidateLimit:(NSUInteger)limit;

/// 当前是否处于组字状态
- (BOOL)isComposing;

/// 读取当前拼写串（preedit），用于 textDocumentProxy.setMarkedText；无组字时返回 nil
- (nullable NSString *)preedit;

/// 读取当前原始输入串（raw input）
- (nullable NSString *)rawInput;

/// 读取当前高亮候选的预览文本
- (nullable NSString *)commitTextPreview;

/// 读取当前页候选词
- (nullable RimeCandidatePage *)currentCandidatePage;

/// 翻页（backward = YES 上一页，NO 下一页）
- (BOOL)changePageBackward:(BOOL)backward;

/// 按全局起始索引懒加载一段候选词，供横向滚动栏与展开网格分页拉取
- (NSArray<RimeCandidateItem *> *)candidatesFromIndex:(NSUInteger)startIndex
                                                limit:(NSUInteger)limit
                                              hasMore:(BOOL * _Nullable)hasMore;

/// 按全局索引选中候选词
- (BOOL)selectCandidateAtIndex:(NSUInteger)index;

/// 按当前页内索引选中候选词
- (BOOL)selectCandidateOnCurrentPageAtIndex:(NSUInteger)index;

/// 读取并消费待上屏文字；无上屏文字时返回 nil
- (nullable NSString *)consumeCommitText;

/// 提交当前组字
- (BOOL)commitComposition;

/// 清空当前组字
- (void)clearComposition;

/// 读取当前方案 ID（例如 "rime_ice" / "double_pinyin_flypy"）
- (nullable NSString *)currentSchemaId;

/// 切换方案（例如 "rime_ice" / "double_pinyin_flypy"）
- (BOOL)selectSchema:(NSString *)schemaId;

/// 设置开关选项（例如 "ascii_mode"）
- (void)setOption:(NSString *)option value:(BOOL)value;

/// 读取开关选项
- (BOOL)getOption:(NSString *)option;

/// 检查指定插件模块是否已注册（如 "lua"、"octagram"）
- (BOOL)hasModule:(NSString *)moduleName;

/// 释放会话并关闭引擎
- (void)shutdown;

@end

NS_ASSUME_NONNULL_END
