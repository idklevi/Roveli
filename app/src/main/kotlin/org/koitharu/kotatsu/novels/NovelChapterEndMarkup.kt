package org.koitharu.kotatsu.novels

internal object NovelChapterEndMarkup {

	fun render(finishedLabel: String, nextLabel: String?, nextUrl: String?): String {
		val button = if (nextLabel != null && nextUrl != null) {
			"<a id=\"roveli-next-chapter\" class=\"kotatsu-next-chapter\" href=\"${nextUrl.escapeHtml()}\">${nextLabel.escapeHtml()}</a>"
		} else ""
		return "<section id=\"roveli-chapter-end\" class=\"kotatsu-chapter-end\"><div id=\"roveli-chapter-finished\" class=\"kotatsu-chapter-finished\">" +
			"${finishedLabel.escapeHtml()}</div>$button</section>"
	}

	fun styles(background: String, foreground: String, buttonBackground: String, buttonForeground: String) = """
		#roveli-chapter-end {
			all: initial !important; display: block !important; box-sizing: border-box !important;
			width: 100% !important; margin: 48px 0 16px !important; padding: 0 !important;
			border: 0 !important; background: $background !important; color: $foreground !important;
			font-family: sans-serif !important; font-size: 16px !important; font-weight: 400 !important;
			line-height: 1.4 !important; text-align: center !important; text-indent: 0 !important;
		}
		#roveli-chapter-finished {
			all: initial !important; display: block !important; box-sizing: border-box !important;
			margin: 0 0 20px !important; padding: 0 !important; border: 0 !important;
			background: transparent !important; color: $foreground !important; opacity: .8 !important;
			font-family: sans-serif !important; font-size: 16px !important; font-weight: 400 !important;
			line-height: 1.4 !important; text-align: center !important; text-indent: 0 !important;
		}
		#roveli-next-chapter {
			all: initial !important; display: flex !important; box-sizing: border-box !important;
			width: 100% !important; min-height: 56px !important; margin: 0 !important; padding: 14px 20px !important;
			align-items: center !important; justify-content: center !important; border: 0 !important;
			border-radius: 999px !important; box-shadow: none !important;
			background: $buttonBackground !important; color: $buttonForeground !important;
			font-family: sans-serif !important; font-size: 16px !important; font-weight: 400 !important;
			line-height: 1.35 !important; text-align: center !important; text-decoration: none !important;
			text-indent: 0 !important; white-space: normal !important; overflow-wrap: anywhere !important;
			word-break: break-word !important;
		}
	""".trimIndent()

	private fun String.escapeHtml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
		.replace("\"", "&quot;").replace("'", "&#39;")
}
