package cn.autoplay.replacement;

import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.MalformedURLException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

final class NavigationLogUpload {
    static final long MAX_UPLOAD_BYTES = 8 * 1024 * 1024;
    private static final String PLAYAUTO_HTTP_ENDPOINT =
            "http://82.157.174.100:8088/navigation-log/token";
    private static final String PLAYAUTO_BUCKET = "ebike-qiniu";
    private static final String HUANAN_UPLOAD = "https://up-z2.qiniup.com";

    private NavigationLogUpload() { }

    static URL tokenEndpoint(String value) throws MalformedURLException {
        if (PLAYAUTO_HTTP_ENDPOINT.equals(value)) return new URL(value);
        return httpsUrl(value);
    }

    private static URL httpsUrl(String value) throws MalformedURLException {
        if (value == null || value.isEmpty()) throw new MalformedURLException("需要 HTTPS 地址");
        URL url = new URL(value);
        if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getHost().isEmpty()
                || url.getUserInfo() != null || url.getRef() != null) {
            throw new MalformedURLException("需要 HTTPS 地址");
        }
        return url;
    }

    static String upload(URL endpoint, File log) throws IOException {
        String filename = log.getName();
        String separator = endpoint.getQuery() == null ? "?" : "&";
        boolean diagnostic = filename.startsWith("Apple-Carplay-Log-Diagnostic-");
        String query = "filename=" + java.net.URLEncoder.encode(filename, "UTF-8")
                + (diagnostic ? "&kind=diagnostic" : "");
        URL request = new URL(endpoint.toExternalForm() + separator + query);
        JSONObject grant = fetchGrant(request);
        String token = grant.optString("token").trim();
        String key = grant.optString("key").trim();
        if (token.isEmpty() || key.isEmpty()) throw new IOException("上传凭证缺少 token 或 key");

        String uploadAddress = grant.optString("uploadUrl");
        URL uploadUrl = httpsUrl(uploadAddress);
        String host = uploadUrl.getHost().toLowerCase(Locale.ROOT);
        if (!host.endsWith(".qiniup.com")) throw new IOException("上传凭证返回了非七牛上传地址");
        if ("http".equals(endpoint.getProtocol())) validateHttpGrant(uploadAddress, token, key, filename);
        postFile(uploadUrl, token, key, log, filename);
        return key;
    }

    private static void validateHttpGrant(String address, String token, String key, String filename)
            throws IOException {
        String directory = "navigation-logs/";
        boolean expectedKey = key.equals(directory + filename);
        if (!(HUANAN_UPLOAD.equals(address) || (HUANAN_UPLOAD + "/").equals(address))
                || !expectedKey) {
            throw new IOException("日志上传目标与配置不一致");
        }
        String[] parts = token.split(":", -1);
        if (parts.length != 3 || !token.matches("[A-Za-z0-9_:=\\-]+")) {
            throw new IOException("日志上传凭证格式有误");
        }
        try {
            String policy = new String(Base64.decode(parts[2], Base64.URL_SAFE), StandardCharsets.UTF_8);
            if (!(PLAYAUTO_BUCKET + ":" + key).equals(new JSONObject(policy).optString("scope"))) {
                throw new IOException("日志上传凭证与指定存储空间不一致");
            }
        } catch (IllegalArgumentException | JSONException exception) {
            throw new IOException("日志上传凭证格式有误");
        }
    }

    private static JSONObject fetchGrant(URL endpoint) throws IOException {
        HttpURLConnection connection = open(endpoint);
        connection.setRequestProperty("Accept", "application/json");
        try {
            checkResponse(connection, "获取上传凭证");
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[2048];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > 16384) throw new IOException("上传凭证响应过大");
                    bytes.write(buffer, 0, count);
                }
                return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            } catch (JSONException exception) {
                throw new IOException("上传凭证格式有误");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static void postFile(URL url, String token, String key, File log, String filename)
            throws IOException {
        String boundary = "PlayAuto-" + UUID.randomUUID();
        String delimiter = "--" + boundary + "\r\n";
        byte[] prefix = (delimiter + "Content-Disposition: form-data; name=\"token\"\r\n\r\n"
                + token + "\r\n" + delimiter + "Content-Disposition: form-data; name=\"key\"\r\n\r\n"
                + key + "\r\n" + delimiter + "Content-Disposition: form-data; name=\"file\"; filename=\""
                + filename + "\"\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8);
        byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = open(url);
        try {
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            connection.setFixedLengthStreamingMode((int) (prefix.length + log.length() + suffix.length));
            try (InputStream input = new FileInputStream(log);
                 OutputStream output = connection.getOutputStream()) {
                output.write(prefix);
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.write(suffix);
            }
            checkResponse(connection, "上传日志");
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection open(URL url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setUseCaches(false);
        return connection;
    }

    private static void checkResponse(HttpURLConnection connection, String operation) throws IOException {
        int status = connection.getResponseCode();
        if (status == 200) return;
        throw new IOException(operation + "失败（HTTP " + status + "）");
    }
}
