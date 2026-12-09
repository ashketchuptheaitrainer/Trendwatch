package app.trendwatch

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity

/**
 * Shows Facebook's own mobile login page inside the app, like a mini browser. The person types
 * their email/password themselves, handles any 2-step code as normal, and this app never sees
 * either. Once logged in, Android keeps the resulting session as cookies on this phone only —
 * nothing is sent anywhere else. Closing this screen (back button) also finishes it once login
 * looks complete.
 */
class FacebookLoginActivity : ComponentActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val webView = WebView(this)
        setContentView(webView)

        CookieManager.getInstance().setAcceptCookie(true)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.userAgentString = webView.settings.userAgentString + " Mobile"

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                if (url != null && (url.contains("m.facebook.com/home") || url.contains("m.facebook.com/?"))) {
                    // Looks logged in — hand control back automatically.
                    finish()
                }
            }
        }
        webView.loadUrl("https://m.facebook.com/login")
    }
}
