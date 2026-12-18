package io.github.azaragoza0215.cardvault;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Card Vault for Android: the Card Vault page in its own window, plus what a web page can't do by itself:
 * Google's on-device text reader (ML Kit), keeping the screen on while scanning, and saving a backup file.
 * The page talks to this app through window.CardVaultNative.
 *
 * Where the page comes from: when the app package carries it (assets/site/index.html, with whatever files it
 * needs next to it), requests for Card Vault's address are answered from those files and nothing is fetched
 * from the website. A package without them loads the page from the website, as the first version did.
 */
public class MainActivity extends Activity {

    private static final String HOME = "https://azaragoza0215.github.io/Card-Vault/";
    private static final String HOME_HOST = "azaragoza0215.github.io";
    private static final String HOME_PATH = "/Card-Vault";

    private static final int REQ_CAMERA = 11;
    private static final int REQ_FILE = 12;

    private WebView web;
    private PermissionRequest pendingCamera;
    private ValueCallback<Uri[]> pendingFile;
    private TextRecognizer reader;
    /** true only while the page showing is Card Vault itself; the bridge does nothing for any other page */
    private volatile boolean onHome;
    /** the "can't reach Card Vault" page was shown: forget it once the real page loads, so Back doesn't return to it */
    private boolean showedError;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        web = new WebView(this);
        web.setBackgroundColor(getColor(R.color.bg));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);            // the collection, settings and scanner memory live here
        s.setMediaPlaybackRequiresUserGesture(false); // the live camera view starts without an extra tap
        s.setSupportMultipleWindows(false);      // "open in new tab" links come to shouldOverrideUrlLoading instead
        s.setAllowFileAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " CardVaultApp/" + versionName());

        web.addJavascriptInterface(new Bridge(), "CardVaultNative");
        web.setWebViewClient(new Pages());
        web.setWebChromeClient(new Chrome());

        if (saved == null || web.restoreState(saved) == null) web.loadUrl(HOME);
    }

    private static boolean isHome(Uri u) {
        if (u == null || !"https".equals(u.getScheme()) || !HOME_HOST.equals(u.getHost())) return false;
        String p = u.getPath();
        return p != null && (p.equals(HOME_PATH) || p.startsWith(HOME_PATH + "/"));
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1";
        }
    }

    /* ---------- pages: Card Vault stays in the app, every other link opens in the phone's browser ---------- */
    private class Pages extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            if (!r.isForMainFrame() || isHome(r.getUrl())) return false;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl()));
            } catch (Exception ignored) {
            }
            return true;
        }

        /** Card Vault's own address is answered from the app's own files (assets/site) when the package carries them. */
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl();
            if (!isHome(u)) return null;
            String path = u.getPath();
            String rel = path.length() > HOME_PATH.length() + 1 ? path.substring(HOME_PATH.length() + 1) : "";
            if (rel.isEmpty() || rel.endsWith("/")) rel = rel + "index.html";
            if (rel.contains("..")) return null;
            try {
                InputStream in = getAssets().open("site/" + rel);
                String type = rel.endsWith(".html") ? "text/html"
                        : rel.endsWith(".json") ? "application/json"
                        : rel.endsWith(".js") ? "text/javascript"
                        : rel.endsWith(".css") ? "text/css"
                        : rel.endsWith(".jpg") || rel.endsWith(".jpeg") ? "image/jpeg"
                        : rel.endsWith(".png") ? "image/png"
                        : rel.endsWith(".webp") ? "image/webp"
                        : "application/octet-stream";
                boolean text = type.startsWith("text/") || type.equals("application/json");
                Map<String, String> head = new HashMap<>();
                head.put("Cache-Control", "no-store");
                return new WebResourceResponse(type, text ? "utf-8" : null, 200, "OK", head, in);
            } catch (IOException notInTheApp) {
                return null; // not one of the app's files: the request goes out as usual
            }
        }

        @Override
        public void onPageStarted(WebView v, String url, Bitmap icon) {
            onHome = isHome(Uri.parse(url));
        }

        @Override
        public void doUpdateVisitedHistory(WebView v, String url, boolean isReload) {
            onHome = isHome(Uri.parse(url));
        }

        @Override
        public void onPageFinished(WebView v, String url) {
            if (showedError && isHome(Uri.parse(url))) {
                showedError = false;
                v.clearHistory();
            }
        }

        @Override
        public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
            if (!r.isForMainFrame()) return;
            onHome = false;
            showedError = true;
            String page = "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'>"
                    + "<body style='font-family:sans-serif;text-align:center;padding:22vh 24px;background:#0f1115;color:#eef0f4'>"
                    + "<h2>Can't reach Card Vault</h2><p style='color:#9aa2b1'>Check your internet connection, then try again.</p>"
                    + "<p><a href='" + HOME + "' style='display:inline-block;margin-top:14px;padding:14px 28px;border-radius:14px;"
                    + "background:#d7261e;color:#fff;text-decoration:none;font-weight:bold'>Try again</a></p></body>";
            v.loadDataWithBaseURL(null, page, "text/html", "utf-8", null);
        }
    }

    /* ---------- camera for the live scanner, and the photo picker for "Albums" ---------- */
    private class Chrome extends WebChromeClient {
        @Override
        public void onPermissionRequest(final PermissionRequest request) {
            boolean camera = false;
            for (String r : request.getResources()) {
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) camera = true;
            }
            Uri from = request.getOrigin();
            if (!camera || !onHome || from == null || !"https".equals(from.getScheme()) || !HOME_HOST.equals(from.getHost())) {
                request.deny();
                return;
            }
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            } else {
                if (pendingCamera != null) pendingCamera.deny();
                pendingCamera = request;
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            }
        }

        /** While the camera starts, the video area is plain black (not Android's grey "play" picture). */
        @Override
        public Bitmap getDefaultVideoPoster() {
            Bitmap black = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
            black.eraseColor(0xFF000000);
            return black;
        }

        @Override
        public void onPermissionRequestCanceled(PermissionRequest request) {
            if (request == pendingCamera) pendingCamera = null;
        }

        @Override
        public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (pendingFile != null) pendingFile.onReceiveValue(null);
            pendingFile = callback;
            Intent pick;
            try {
                pick = params.createIntent();
            } catch (Exception e) {
                pick = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            }
            try {
                startActivityForResult(pick, REQ_FILE);
            } catch (ActivityNotFoundException e) {
                pendingFile = null;
                callback.onReceiveValue(null);
                Toast.makeText(MainActivity.this, "No app on this phone can pick a file", Toast.LENGTH_LONG).show();
            }
            return true;
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != REQ_CAMERA || pendingCamera == null) return;
        PermissionRequest request = pendingCamera;
        pendingCamera = null;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
        } else {
            request.deny();
            Toast.makeText(this, "Card Vault needs the camera to scan cards. You can allow it in the phone's Settings › Apps › Card Vault.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != REQ_FILE || pendingFile == null) return;
        ValueCallback<Uri[]> callback = pendingFile;
        pendingFile = null;
        Uri[] picked = WebChromeClient.FileChooserParams.parseResult(result, data);
        if (result == RESULT_OK && data != null && data.getClipData() != null) { // several files picked at once
            ClipData many = data.getClipData();
            picked = new Uri[many.getItemCount()];
            for (int i = 0; i < picked.length; i++) picked[i] = many.getItemAt(i).getUri();
        }
        callback.onReceiveValue(picked);
    }

    /* ---------- what the page can ask the app to do (window.CardVaultNative) ---------- */
    private class Bridge {

        /** Read the text in a picture. The answer comes back to the page as window.__cvNative(id, json, error). */
        @JavascriptInterface
        public void ocr(final int id, final String jpegBase64) {
            if (!onHome) {
                answer(id, null, "not allowed");
                return;
            }
            final long t0 = SystemClock.elapsedRealtime();
            try {
                byte[] raw = Base64.decode(jpegBase64, Base64.DEFAULT);
                final Bitmap picture = BitmapFactory.decodeByteArray(raw, 0, raw.length);
                if (picture == null) {
                    answer(id, null, "could not open the picture");
                    return;
                }
                final double w = picture.getWidth(), h = picture.getHeight();
                reader().process(InputImage.fromBitmap(picture, 0))
                        .addOnSuccessListener(text -> {
                            try {
                                JSONArray lines = new JSONArray();
                                for (Text.TextBlock block : text.getTextBlocks()) {
                                    for (Text.Line line : block.getLines()) {
                                        Rect box = line.getBoundingBox();
                                        if (box == null) continue;
                                        JSONObject l = new JSONObject();
                                        l.put("t", line.getText());
                                        l.put("x0", box.left / w);
                                        l.put("y0", box.top / h);
                                        l.put("x1", box.right / w);
                                        l.put("y1", box.bottom / h);
                                        lines.put(l);
                                    }
                                }
                                JSONObject out = new JSONObject();
                                out.put("text", text.getText());
                                out.put("lines", lines);
                                out.put("ms", SystemClock.elapsedRealtime() - t0);
                                out.put("w", (int) w);
                                out.put("h", (int) h);
                                answer(id, out.toString(), null);
                            } catch (Exception e) {
                                answer(id, null, String.valueOf(e));
                            } finally {
                                picture.recycle();
                            }
                        })
                        .addOnFailureListener(e -> {
                            picture.recycle();
                            answer(id, null, String.valueOf(e));
                        });
            } catch (Throwable e) {
                answer(id, null, String.valueOf(e));
            }
        }

        /** Keep the screen from dimming while the scanner is open. */
        @JavascriptInterface
        public void keepAwake(final boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        /** Copy text (scan logs, a backup) to the clipboard. */
        @JavascriptInterface
        public boolean copy(String text) {
            if (!onHome) return false;
            try {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                clipboard.setPrimaryClip(ClipData.newPlainText("Card Vault", text));
                return true;
            } catch (Throwable e) {
                return false; // far too big for the clipboard: the page tells the user to use the download instead
            }
        }

        /** Save a text file (the backup) into the phone's Downloads folder. */
        @JavascriptInterface
        public boolean saveText(String name, String text) {
            if (!onHome) return false;
            try {
                String safe = String.valueOf(name).replaceAll("[^A-Za-z0-9._ -]", "_");
                byte[] data = String.valueOf(text).getBytes(StandardCharsets.UTF_8);
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues row = new ContentValues();
                    row.put(MediaStore.Downloads.DISPLAY_NAME, safe);
                    row.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                    row.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri file = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, row);
                    if (file == null) return false;
                    try (OutputStream out = getContentResolver().openOutputStream(file)) {
                        if (out == null) return false;
                        out.write(data);
                    }
                } else {
                    File folder = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (folder == null) return false;
                    try (OutputStream out = new FileOutputStream(new File(folder, safe))) {
                        out.write(data);
                    }
                }
                return true;
            } catch (Throwable e) {
                return false;
            }
        }

        /** The app's version, shown next to the page's own version number. */
        @JavascriptInterface
        public String version() {
            return versionName();
        }
    }

    private synchronized TextRecognizer reader() {
        if (reader == null) reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        return reader;
    }

    private void answer(final int id, final String json, final String error) {
        final String js = "window.__cvNative&&window.__cvNative(" + id + ","
                + (json == null ? "null" : JSONObject.quote(json)) + ","
                + (error == null ? "null" : JSONObject.quote(error)) + ")";
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript(js, null);
        });
    }

    /* ---------- the usual app plumbing ---------- */
    @Override
    public void onBackPressed() {
        // the page puts each open sheet in its history, so Back closes the sheet first and leaves the app last
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null) web.saveState(out);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override
    protected void onPause() {
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        try {
            if (reader != null) reader.close();
        } catch (Exception ignored) {
        }
        if (web != null) {
            web.removeJavascriptInterface("CardVaultNative");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
