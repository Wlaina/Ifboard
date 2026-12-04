using System.Net;
using System.Runtime.InteropServices;

namespace IfboardWin.Services;

/// <summary>
/// 使用 Windows 10+ 内置的 DNS-SD API（`dnsapi.dll` 中的 `DnsServiceRegister`）广播 `_ifboard._tcp.local`，
/// 供 iOS 端通过 `NWBrowser` 在局域网内自动发现电脑（不依赖任何第三方 Bonjour 运行时）。
/// TXT 记录仅包含协议版本与平台标识，不含任何配对码或敏感凭据。
/// </summary>
internal sealed class MdnsAdvertiser : IDisposable
{
    public const string ServiceType = "_ifboard._tcp.local";
    private const uint DnsQueryRequestVersion1 = 1;
    private const uint DnsRequestPending = 9506;

    [StructLayout(LayoutKind.Sequential)]
    private struct DNS_SERVICE_CANCEL
    {
        public nint Reserved;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct DNS_SERVICE_REGISTER_REQUEST
    {
        public uint Version;
        public uint InterfaceIndex;
        public nint ServiceInstance;
        public nint RegisterCompletionCallback;
        public nint QueryContext;
        public nint Credentials;
        public int UnicastEnabled;
    }

    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate void DnsServiceRegisterCompleteCallback(uint status, nint queryContext, nint instance);

    [DllImport("dnsapi.dll", CharSet = CharSet.Unicode)]
    private static extern nint DnsServiceConstructInstance(
        string pServiceName,
        string pHostName,
        nint pIp4,
        nint pIp6,
        ushort wPort,
        ushort wPriority,
        ushort wWeight,
        uint dwPropertiesCount,
        [MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] keys,
        [MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] values
    );

    [DllImport("dnsapi.dll")]
    private static extern void DnsServiceFreeInstance(nint pInstance);

    [DllImport("dnsapi.dll")]
    private static extern uint DnsServiceRegister(
        ref DNS_SERVICE_REGISTER_REQUEST pRequest,
        ref DNS_SERVICE_CANCEL pCancel
    );

    [DllImport("dnsapi.dll")]
    private static extern uint DnsServiceDeRegister(
        ref DNS_SERVICE_REGISTER_REQUEST pRequest,
        nint pCancel
    );

    [DllImport("dnsapi.dll")]
    private static extern uint DnsServiceRegisterCancel(ref DNS_SERVICE_CANCEL pCancelHandle);

    private readonly object _gate = new();
    private readonly DnsServiceRegisterCompleteCallback _registerCallback;
    private readonly DnsServiceRegisterCompleteCallback _deregisterCallback;
    private readonly ManualResetEventSlim _deregisterDone = new(false);

    private nint _serviceInstance;
    private DNS_SERVICE_CANCEL _cancel;
    private bool _registerPending;
    private bool _registered;
    private bool _disposed;

    private MdnsAdvertiser(string instanceLabel, ushort port, int protocolVersion)
    {
        _registerCallback = OnRegisterComplete;
        _deregisterCallback = OnDeRegisterComplete;

        var safeInstance = SanitizeLabel(instanceLabel);
        var serviceName = $"{safeInstance}.{ServiceType}";
        var hostName = $"{Dns.GetHostName()}.local";
        string[] keys = ["ver", "plat"];
        string[] values = [protocolVersion.ToString(), "windows"];

        _serviceInstance = DnsServiceConstructInstance(
            serviceName,
            hostName,
            nint.Zero,
            nint.Zero,
            port,
            0,
            0,
            (uint)keys.Length,
            keys,
            values
        );
        if (_serviceInstance == nint.Zero)
            throw new InvalidOperationException("DnsServiceConstructInstance returned null");

        var req = new DNS_SERVICE_REGISTER_REQUEST
        {
            Version = DnsQueryRequestVersion1,
            InterfaceIndex = 0,
            ServiceInstance = _serviceInstance,
            RegisterCompletionCallback = Marshal.GetFunctionPointerForDelegate(_registerCallback),
            QueryContext = nint.Zero,
            Credentials = nint.Zero,
            UnicastEnabled = 0
        };

        var rc = DnsServiceRegister(ref req, ref _cancel);
        if (rc == DnsRequestPending)
        {
            _registerPending = true;
            ClipboardSyncService.Log($"mdns register pending: {serviceName} port={port} ver={protocolVersion}");
        }
        else if (rc == 0)
        {
            _registered = true;
            ClipboardSyncService.Log($"mdns registered: {serviceName} port={port} ver={protocolVersion}");
        }
        else
        {
            DnsServiceFreeInstance(_serviceInstance);
            _serviceInstance = nint.Zero;
            throw new InvalidOperationException($"DnsServiceRegister failed with status {rc}");
        }
    }

    /// <summary>尝试启动 mDNS 服务广播；在不支持的系统或失败时记录日志并返回 null，不影响原有 UDP/TCP 服务。</summary>
    public static MdnsAdvertiser? TryStart(string deviceName, string deviceId, ushort port, int protocolVersion = 3)
    {
        try
        {
            var suffix = deviceId.Length >= 4 ? deviceId[^4..] : deviceId;
            var label = string.IsNullOrWhiteSpace(suffix) ? deviceName : $"{deviceName}-{suffix}";
            return new MdnsAdvertiser(label, port, protocolVersion);
        }
        catch (Exception ex)
        {
            ClipboardSyncService.Log($"mdns start skipped: {ex.GetType().Name}: {ex.Message}");
            return null;
        }
    }

    private void OnRegisterComplete(uint status, nint queryContext, nint instance)
    {
        if (instance != nint.Zero)
        {
            try { DnsServiceFreeInstance(instance); } catch { }
        }
        lock (_gate)
        {
            _registerPending = false;
            _registered = (status == 0);
        }
        ClipboardSyncService.Log(status == 0
            ? "mdns register completed"
            : $"mdns register callback status={status}");
    }

    private void OnDeRegisterComplete(uint status, nint queryContext, nint instance)
    {
        if (instance != nint.Zero)
        {
            try { DnsServiceFreeInstance(instance); } catch { }
        }
        _deregisterDone.Set();
    }

    private static string SanitizeLabel(string raw)
    {
        var chars = raw
            .Trim()
            .Select(c => c == '.' || char.IsControl(c) ? '-' : c)
            .ToArray();
        var s = new string(chars).Trim('-');
        if (s.Length > 48) s = s[..48];
        return string.IsNullOrEmpty(s) ? "Ifboard-PC" : s;
    }

    public void Dispose()
    {
        nint instToFree;
        bool shouldCancel;
        bool shouldDeregister;
        DNS_SERVICE_CANCEL cancelCopy;

        lock (_gate)
        {
            if (_disposed) return;
            _disposed = true;
            instToFree = _serviceInstance;
            _serviceInstance = nint.Zero;
            shouldCancel = _registerPending;
            shouldDeregister = _registered;
            cancelCopy = _cancel;
            _registerPending = false;
            _registered = false;
        }

        if (shouldCancel)
        {
            try { DnsServiceRegisterCancel(ref cancelCopy); } catch { }
        }

        if (shouldDeregister && instToFree != nint.Zero)
        {
            try
            {
                var req = new DNS_SERVICE_REGISTER_REQUEST
                {
                    Version = DnsQueryRequestVersion1,
                    InterfaceIndex = 0,
                    ServiceInstance = instToFree,
                    RegisterCompletionCallback = Marshal.GetFunctionPointerForDelegate(_deregisterCallback),
                    QueryContext = nint.Zero,
                    Credentials = nint.Zero,
                    UnicastEnabled = 0
                };
                var rc = DnsServiceDeRegister(ref req, nint.Zero);
                if (rc == DnsRequestPending)
                {
                    _deregisterDone.Wait(TimeSpan.FromMilliseconds(500));
                }
            }
            catch
            {
                // 反注册失败不影响关闭流程
            }
        }

        if (instToFree != nint.Zero)
        {
            try { DnsServiceFreeInstance(instToFree); } catch { }
        }
        _deregisterDone.Dispose();
    }
}
