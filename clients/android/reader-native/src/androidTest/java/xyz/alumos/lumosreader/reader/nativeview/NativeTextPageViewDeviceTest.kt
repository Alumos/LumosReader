package xyz.alumos.lumosreader.reader.nativeview

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import android.view.View

class NativeTextPageViewInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            verifyEmptyTextClearsPreviouslyRenderedContent()
            verifyTrailingNewlineAddsOneSyntheticLayoutLine()
            result.putString(REPORT_KEY_STREAMRESULT, "\nOK (2 device checks)\n")
            finish(Activity.RESULT_OK, result)
        } catch (error: Throwable) {
            result.putString(REPORT_KEY_STREAMRESULT, "\nFAILED: ${Log.getStackTraceString(error)}\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun verifyEmptyTextClearsPreviouslyRenderedContent() {
        var beforePixels = 0
        var afterPixels = 0
        runOnMainSync {
            val view = NativeTextPageView(targetContext)
            val width = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
            val height = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
            view.measure(width, height)
            view.layout(0, 0, 600, 800)

            view.setText("previous chapter text")
            beforePixels = render(view).useBitmap(::nonWhitePixels)
            view.setText("")
            afterPixels = render(view).useBitmap(::nonWhitePixels)
        }

        check(beforePixels > 0) { "non-empty text did not render" }
        check(afterPixels == 0) { "empty text retained $afterPixels non-background pixels" }
    }

    private fun verifyTrailingNewlineAddsOneSyntheticLayoutLine() {
        var actualLines = 0
        runOnMainSync {
            val text = "paragraph\n"
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, TextPaint().apply { textSize = 40f }, 500)
                .setIncludePad(false)
                .build()
            actualLines = layout.lineCount
        }

        check(actualLines == 2) { "expected 2 platform lines, got $actualLines" }
        check(nativeVisibleLineCount(actualLines, endsWithNewline = true) == 1)
    }

    private fun render(view: View): Bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
        it.eraseColor(Color.WHITE)
        view.draw(Canvas(it))
    }

    private fun nonWhitePixels(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { it != Color.WHITE }
    }

    private inline fun <T> Bitmap.useBitmap(block: (Bitmap) -> T): T = try {
        block(this)
    } finally {
        recycle()
    }
}
