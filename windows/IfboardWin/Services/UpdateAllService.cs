using IfboardWin.Models;

namespace IfboardWin.Services;

/// <summary>
/// 「检查更新与同步」一键编排器（规格 E）：
/// 依次检查：软件 → 雾凇词库 → 万象词库 → 万象语法模型 → 已下载方案 → 执行一次同步；
/// 逐项列出状态，有更新的项支持「全部更新」。
/// </summary>
public static class UpdateAllService
{
    public enum ItemState
    {
        Pending,
        Checking,
        UpToDate,
        UpdateAvailable,
        NotInstalled,
        Synced,
        Skipped,
        Failed
    }

    public sealed class CheckItem
    {
        public required string Key { get; init; }
        public required string Title { get; init; }
        public ItemState State { get; set; } = ItemState.Pending;
        public string Detail { get; set; } = "等待检查…";
        public string? ActionUrl { get; set; }
        public Func<IProgress<string>?, CancellationToken, Task>? UpdateAsync { get; set; }
        public bool CanAutoUpdate => State == ItemState.UpdateAvailable && UpdateAsync != null;
    }

    public sealed class CheckHooks
    {
        public Func<CancellationToken, Task<(bool Success, string Message, string? DownloadPage)>> CheckApp { get; init; } =
            WebDavService.CheckAppReleaseAsync;
        public Func<CancellationToken, Task<RimeIceDictUpdater.RemoteRelease>> CheckRimeIce { get; init; } =
            ct => RimeIceDictUpdater.CheckUpdateAsync(null, ct);
        public Func<RimeIceDictUpdater.RemoteRelease, bool> HasRimeIceUpdate { get; init; } =
            r => RimeIceDictUpdater.HasUpdateAvailable(r);
        public Func<RimeIceDictUpdater.RemoteRelease, IProgress<string>?, CancellationToken, Task> UpdateRimeIce { get; init; } =
            (r, p, ct) => RimeIceDictUpdater.UpdateFromReleaseAsync(r, p, null, null, deployAfter: false, ct);
        public Func<bool> IsWanxiangInstalled { get; init; } = () => WanxiangDictService.IsDownloaded();
        /// <summary>正在用万象词库：一键检查时跳过雾凇；下载过万象但正在用雾凇时跳过万象</summary>
        public Func<bool> IsWanxiangActive { get; init; } = () => WanxiangDictService.IsActive();
        public Func<CancellationToken, Task<WanxiangDictService.RemoteRelease>> CheckWanxiang { get; init; } =
            ct => WanxiangDictService.CheckUpdateAsync(null, ct);
        public Func<WanxiangDictService.RemoteRelease, bool> HasWanxiangUpdate { get; init; } =
            r => WanxiangDictService.HasUpdateAvailable(r);
        public Func<WanxiangDictService.RemoteRelease, IProgress<string>?, CancellationToken, Task> UpdateWanxiang { get; init; } =
            (r, p, ct) => WanxiangDictService.UpdateFromReleaseAsync(r,
                p != null ? new Progress<(long Done, string Stage)>(x => p.Report(x.Stage)) : null,
                null, null, null, deployAfter: false, ct);
        public Func<bool> IsGrammarInstalled { get; init; } = GrammarModelService.IsLocalModelValid;
        public Func<CancellationToken, Task<GrammarRemoteInfo>> CheckGrammar { get; init; } = GrammarModelService.FetchRemoteInfoAsync;
        public Func<GrammarRemoteInfo, bool> HasGrammarUpdate { get; init; } = GrammarModelService.HasUpdateAvailable;
        public Func<GrammarRemoteInfo, IProgress<string>?, CancellationToken, Task> UpdateGrammar { get; init; } =
            (r, p, ct) => GrammarModelService.DownloadAndInstallAsync(r,
                p != null ? new Progress<(long D, long T, double S, string St)>(x => p.Report(x.St)) : null, ct, deployAfter: false);
        public Func<List<(SchemaCatalogService.CatalogSchemaEntry Entry, SchemaCatalogService.InstalledSchemaRecord Installed)>> FindUpdatableSchemas { get; init; } =
            () => SchemaCatalogService.FindUpdatableSchemas();
        public Func<int> CountInstalledCatalogSchemas { get; init; } =
            () => SchemaCatalogService.LoadInstalledRecords().Count;
        public Func<SchemaCatalogService.CatalogSchemaEntry, IProgress<string>?, CancellationToken, Task> UpdateSchema { get; init; } =
            (e, p, ct) => SchemaCatalogService.DownloadAndInstallAsync(e, null, null, null, p, ct);
        public Func<bool> CanSync { get; init; } = () => Features.DictSyncAvailable();
        public Func<bool> NeedsRestoreChoice { get; init; } = () => AppSettingsService.Load().PendingRestoreSyncChoice;
        public Func<IProgress<string>?, CancellationToken, Task<SyncResult>> RunSync { get; init; } =
            (p, ct) => WebDavService.SyncUserDbAsync(WebDavService.LoadConfig(), p, ct);
    }

    public static async Task<List<CheckItem>> RunAllChecksAsync(
        Action<CheckItem>? onItemUpdated = null,
        CheckHooks? hooks = null,
        CancellationToken ct = default)
    {
        hooks ??= new CheckHooks();
        var items = new List<CheckItem>
        {
            new() { Key = "app", Title = "软件版本" },
            new() { Key = "rime_ice", Title = "雾凇词库" },
            new() { Key = "wanxiang", Title = "万象词库" },
            new() { Key = "grammar", Title = "万象语法模型" },
            new() { Key = "schemas", Title = "已下载的输入方案" },
            new() { Key = "sync", Title = "词库与设置同步" }
        };

        void Notify(CheckItem it) => onItemUpdated?.Invoke(it);

        // 1. 软件
        var appItem = items[0];
        appItem.State = ItemState.Checking;
        appItem.Detail = "正在检查新版本…";
        Notify(appItem);
        try
        {
            var (_, msg, url) = await hooks.CheckApp(ct);
            if (!string.IsNullOrEmpty(url))
            {
                appItem.State = ItemState.UpdateAvailable;
                appItem.Detail = msg;
                appItem.ActionUrl = url;
            }
            else
            {
                appItem.State = ItemState.UpToDate;
                appItem.Detail = msg;
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch (Exception ex)
        {
            appItem.State = ItemState.Failed;
            appItem.Detail = ex.Message;
        }
        Notify(appItem);

        // 2. 雾凇词库
        var iceItem = items[1];
        var wanxiangActive = false;
        try { wanxiangActive = hooks.IsWanxiangActive(); } catch { }
        iceItem.State = ItemState.Checking;
        iceItem.Detail = "正在检查雾凇词库…";
        Notify(iceItem);
        if (wanxiangActive)
        {
            // 正在用万象：雾凇不在这里提示，随软件内置版更新；想更新仍可在「词库与联想」页单独点
            iceItem.State = ItemState.Skipped;
            iceItem.Detail = "正在用万象词库，雾凇不检查（随软件内置版更新）";
        }
        else try
        {
            var remote = await hooks.CheckRimeIce(ct);
            if (hooks.HasRimeIceUpdate(remote))
            {
                iceItem.State = ItemState.UpdateAvailable;
                iceItem.Detail = $"有新版（{remote.TagName}，{remote.TotalBytes / 1048576.0:0.#} MB）";
                iceItem.UpdateAsync = (p, token) => hooks.UpdateRimeIce(remote, p, token);
            }
            else
            {
                iceItem.State = ItemState.UpToDate;
                iceItem.Detail = $"已是最新（{remote.TagName}）";
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch (Exception ex)
        {
            iceItem.State = ItemState.Failed;
            iceItem.Detail = ex.Message;
        }
        Notify(iceItem);

        // 3. 万象词库
        var wxItem = items[2];
        if (!hooks.IsWanxiangInstalled())
        {
            wxItem.State = ItemState.NotInstalled;
            wxItem.Detail = "未下载（可在「词库与联想」页按需切换）";
            Notify(wxItem);
        }
        else if (!wanxiangActive)
        {
            // 下载过但正在用雾凇：万象不在这里提示；想更新仍可在「词库与联想」页单独点
            wxItem.State = ItemState.Skipped;
            wxItem.Detail = "正在用雾凇词库，万象不检查";
            Notify(wxItem);
        }
        else
        {
            wxItem.State = ItemState.Checking;
            wxItem.Detail = "正在检查万象词库…";
            Notify(wxItem);
            try
            {
                var remote = await hooks.CheckWanxiang(ct);
                if (hooks.HasWanxiangUpdate(remote))
                {
                    wxItem.State = ItemState.UpdateAvailable;
                    wxItem.Detail = $"发现新版万象词库 v{remote.Version}";
                    wxItem.UpdateAsync = (p, token) => hooks.UpdateWanxiang(remote, p, token);
                }
                else
                {
                    wxItem.State = ItemState.UpToDate;
                    wxItem.Detail = $"已是最新（v{remote.Version}）";
                }
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
            catch (Exception ex)
            {
                wxItem.State = ItemState.Failed;
                wxItem.Detail = ex.Message;
            }
            Notify(wxItem);
        }

        // 4. 语法模型
        var gramItem = items[3];
        if (!hooks.IsGrammarInstalled())
        {
            gramItem.State = ItemState.NotInstalled;
            gramItem.Detail = "未安装（可选，约 400 MB）";
            Notify(gramItem);
        }
        else
        {
            gramItem.State = ItemState.Checking;
            gramItem.Detail = "正在检查万象语法模型…";
            Notify(gramItem);
            try
            {
                var remote = await hooks.CheckGrammar(ct);
                if (hooks.HasGrammarUpdate(remote))
                {
                    gramItem.State = ItemState.UpdateAvailable;
                    gramItem.Detail = $"发现新版本（{remote.SizeBytes / 1024d / 1024d:F0} MB，{remote.Source}）";
                    gramItem.UpdateAsync = (p, token) => hooks.UpdateGrammar(remote, p, token);
                }
                else
                {
                    gramItem.State = ItemState.UpToDate;
                    gramItem.Detail = "已是最新";
                }
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
            catch (Exception ex)
            {
                gramItem.State = ItemState.Failed;
                gramItem.Detail = ex.Message;
            }
            Notify(gramItem);
        }

        // 5. 已下载的输入方案
        var schemaItem = items[4];
        schemaItem.State = ItemState.Checking;
        schemaItem.Detail = "正在核对已下载方案摘要…";
        Notify(schemaItem);
        try
        {
            var installedCount = hooks.CountInstalledCatalogSchemas();
            if (installedCount == 0)
            {
                schemaItem.State = ItemState.NotInstalled;
                schemaItem.Detail = "暂无通过目录下载的方案";
            }
            else
            {
                var updatable = hooks.FindUpdatableSchemas();
                if (updatable.Count == 0)
                {
                    schemaItem.State = ItemState.UpToDate;
                    schemaItem.Detail = $"已下载 {installedCount} 套方案，全部为最新";
                }
                else
                {
                    schemaItem.State = ItemState.UpdateAvailable;
                    schemaItem.Detail = $"有 {updatable.Count} 套方案可更新：{string.Join("、", updatable.Select(x => x.Entry.Name))}";
                    schemaItem.UpdateAsync = async (p, token) =>
                    {
                        foreach (var (entry, _) in updatable)
                            await hooks.UpdateSchema(entry, p, token);
                    };
                }
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch (Exception ex)
        {
            schemaItem.State = ItemState.Failed;
            schemaItem.Detail = ex.Message;
        }
        Notify(schemaItem);

        // 6. 同步
        var syncItem = items[5];
        if (!hooks.CanSync())
        {
            syncItem.State = ItemState.Skipped;
            syncItem.Detail = "同步总开关已关闭或未配置云同步";
            Notify(syncItem);
        }
        else if (hooks.NeedsRestoreChoice())
        {
            syncItem.State = ItemState.Skipped;
            syncItem.Detail = "刚导入过备份，请先在「同步与传输」页点「立即同步」选择以云端还是以备份为准";
            Notify(syncItem);
        }
        else
        {
            syncItem.State = ItemState.Checking;
            syncItem.Detail = "正在同步词库与设置…";
            Notify(syncItem);
            try
            {
                var prog = new Progress<string>(msg =>
                {
                    syncItem.Detail = msg;
                    Notify(syncItem);
                });
                var res = await hooks.RunSync(prog, ct);
                syncItem.State = ItemState.Synced;
                syncItem.Detail = $"已完成（{res.Via}）：词库 +{res.Uploaded}/↓{res.Downloaded}，设置 +{res.SettingsUploaded}/↓{res.SettingsDownloaded}";
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
            catch (Exception ex)
            {
                syncItem.State = ItemState.Failed;
                syncItem.Detail = "同步失败：" + ex.Message;
            }
            Notify(syncItem);
        }

        return items;
    }

    /// <summary>依次执行所有有自动更新动作的项；各项只换文件，全部换完统一部署一次，中途取消也会部署已换好的</summary>
    public static async Task<(int Succeeded, int Failed)> UpdateAllAvailableAsync(
        IReadOnlyList<CheckItem> items,
        Action<CheckItem>? onItemUpdated = null,
        CancellationToken ct = default,
        Func<Task>? deploy = null)
    {
        deploy ??= RimeProcessService.DeployOrThrowAsync;
        var done = new List<CheckItem>();
        var fail = 0;
        try
        {
            fail = await ReplaceAllAsync(items.Where(i => i.CanAutoUpdate).ToList(), done, onItemUpdated, ct);
        }
        finally
        {
            if (done.Count > 0)
            {
                void Mark(string detail)
                {
                    foreach (var it in done)
                    {
                        it.Detail = detail;
                        onItemUpdated?.Invoke(it);
                    }
                }
                try
                {
                    Mark("已更新，正在重新部署…");
                    await deploy();
                    Mark("已更新完成");
                }
                catch (Exception ex)
                {
                    Mark("文件已更新，但重新部署没成功：" + ex.Message + "。请在控制中心左下角点「重新部署」");
                }
            }
        }
        return (done.Count, fail);
    }

    private static async Task<int> ReplaceAllAsync(
        List<CheckItem> items, List<CheckItem> done, Action<CheckItem>? onItemUpdated, CancellationToken ct)
    {
        var fail = 0;
        foreach (var item in items)
        {
            ct.ThrowIfCancellationRequested();
            var before = item.Detail;
            item.State = ItemState.Checking;
            item.Detail = $"正在更新 {item.Title}…";
            onItemUpdated?.Invoke(item);
            try
            {
                var prog = new Progress<string>(msg =>
                {
                    item.Detail = msg;
                    onItemUpdated?.Invoke(item);
                });
                await item.UpdateAsync!(prog, ct);
                item.State = ItemState.UpToDate;
                item.Detail = "已更新，等其他项换完一起部署";
                item.UpdateAsync = null;
                done.Add(item);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                item.State = ItemState.UpdateAvailable;
                item.Detail = before;
                onItemUpdated?.Invoke(item);
                throw;
            }
            catch (Exception ex)
            {
                item.State = ItemState.Failed;
                item.Detail = "更新失败（已自动回滚）：" + ex.Message;
                fail++;
            }
            onItemUpdated?.Invoke(item);
        }
        return fail;
    }
}
