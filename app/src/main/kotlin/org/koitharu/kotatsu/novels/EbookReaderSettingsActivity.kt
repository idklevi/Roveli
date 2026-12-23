package org.koitharu.kotatsu.novels

import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.koitharu.kotatsu.R

class EbookReaderSettingsActivity : AppCompatActivity() {
	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(TextView(this).apply {
			text = getString(R.string.ebook_reader_settings)
			textSize = 20f
			gravity = Gravity.CENTER
		})
		NovelReaderSettingsSheet(
			this,
			NovelStore(applicationContext).settings(),
			{},
			{},
			showTtsTab = false,
			showPagePreview = false,
		).show().setOnDismissListener { finish() }
	}
}
