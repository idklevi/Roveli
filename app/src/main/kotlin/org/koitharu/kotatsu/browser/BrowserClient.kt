package org.koitharu.kotatsu.browser

import android.graphics.Bitmap
import android.os.Build
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.annotation.RequiresApi
import org.koitharu.kotatsu.core.network.webview.SafeWebViewClient
import org.koitharu.kotatsu.core.util.ext.findActivity

open class BrowserClient(
	private val callback: BrowserCallback,
) : SafeWebViewClient() {

	@RequiresApi(Build.VERSION_CODES.O)
	override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
		(view.context.findActivity() as? BaseBrowserActivity)?.finish()
		return super.onRenderProcessGone(view, detail)
	}

	/**
	 * https://stackoverflow.com/questions/57414530/illegalstateexception-reasonphrase-cant-be-empty-with-android-webview
	 */

	override fun onPageFinished(webView: WebView, url: String) {
		super.onPageFinished(webView, url)
		callback.onLoadingStateChanged(isLoading = false)
	}

	override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
		super.onPageStarted(view, url, favicon)
		callback.onLoadingStateChanged(isLoading = true)
	}

	override fun onPageCommitVisible(view: WebView, url: String) {
		super.onPageCommitVisible(view, url)
		callback.onTitleChanged(view.title.orEmpty(), url)
	}

	override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
		super.doUpdateVisitedHistory(view, url, isReload)
		callback.onHistoryChanged()
	}
}
