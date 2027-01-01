using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Sockets;
using System.Security.Authentication;

namespace IfboardWin.Services;

/// <summary>把下载、检查更新时的异常换成看得懂的话：不露出 HTTP 状态码和英文异常</summary>
public static class NetErrors
{
    /// <summary>GitHub 对没登录的查询按 IP 限次数，用代理时很多人共用一个 IP，很容易用完</summary>
    public static bool IsRateLimited(Exception? ex)
    {
        for (; ex != null; ex = ex.InnerException)
            if (ex is HttpRequestException { StatusCode: HttpStatusCode.Forbidden or HttpStatusCode.TooManyRequests }) return true;
        return false;
    }

    /// <summary>GitHub 和备用源都没成时给用户看的话</summary>
    public static HttpRequestException AllSourcesFailed(Exception github) => new(
        IsRateLimited(github)
            ? "GitHub 请求已达上限，备用源不可用，请稍后重试。"
            : "无法连接 GitHub，备用源不可用，请稍后重试。",
        github);

    public static string Describe(Exception ex)
    {
        // 自己写的中文提示原样给；系统和网络库的英文提示换掉
        for (Exception? e = ex; e != null; e = e.InnerException)
            if (!FromNetworkStack(e) && IsPlainChinese(e.Message)) return e.Message;

        for (Exception? e = ex; e != null; e = e.InnerException)
        {
            switch (e)
            {
                case HttpRequestException { StatusCode: HttpStatusCode.Forbidden or HttpStatusCode.TooManyRequests }:
                    return "请求过于频繁，请稍后重试。";
                case HttpRequestException { StatusCode: HttpStatusCode.NotFound }:
                    return "服务器上未找到文件。";
                case HttpRequestException { StatusCode: not null }:
                    return "服务暂不可用，请稍后重试。";
                case TimeoutException or TaskCanceledException:
                    return "连接超时，请检查网络。";
                case HttpRequestException or SocketException or AuthenticationException:
                    return "网络不可用，请检查连接。";
                case System.Text.Json.JsonException or KeyNotFoundException:
                    return "服务器响应格式无效。";
                case UnauthorizedAccessException:
                    return "无法写入文件，请检查权限及文件占用情况。";
                case IOException:
                    return "文件读写失败，请检查可用空间。";
            }
        }
        return "操作失败，请稍后重试。";
    }

    /// <summary>系统网络库抛的：中文 Windows 上文字也是中文（「不知道这样的主机。(api.github.com:443)」），但不是给人看的</summary>
    private static bool FromNetworkStack(Exception e) =>
        e is SocketException or AuthenticationException or HttpRequestException { HttpRequestError: not HttpRequestError.Unknown }
        || e is HttpRequestException { InnerException: SocketException or AuthenticationException or IOException };

    /// <summary>有中文，而且没夹着状态码或英文异常</summary>
    private static bool IsPlainChinese(string message) =>
        message.Any(c => c is >= '\u4e00' and <= '\u9fff') &&
        !message.Contains("HTTP", StringComparison.Ordinal) &&
        !message.Contains("status code", StringComparison.OrdinalIgnoreCase) &&
        !message.Contains("Exception", StringComparison.Ordinal);
}
