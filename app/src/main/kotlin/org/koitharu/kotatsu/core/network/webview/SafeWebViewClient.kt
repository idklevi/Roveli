package org.koitharu.kotatsu.core.network.webview

import android.os.Build
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi

/**
 * Survives the loss of the page renderer, which Android kills when memory is low.
 * All WebViews share that process, and the app is closed unless the client of every one of them handles it.
 */
open class SafeWebViewClient : WebViewClient() {

	@RequiresApi(Build.VERSION_CODES.O)
	override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
		view.tag = RendererGone
		return true
	}

	private object RendererGone

	companion object {

		/** True once the renderer is gone. The view cannot be used any more and must be destroyed. */
		val WebView.isRendererGone: Boolean
			get() = tag === RendererGone
	}
}
