package dev.silas.appstream.helper

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/** Searchable list of the installed apps that have a launcher icon. */
object AppPicker {
    class App(val pkg: String, val label: String, val icon: Drawable?)

    fun label(a: Activity, pkg: String): String? = try {
        if (a.packageManager.getLaunchIntentForPackage(pkg) == null) null
        else a.packageManager.getApplicationLabel(a.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) { null }

    /** Slow (loads every icon): call off the main thread. */
    fun load(a: Activity): List<App> {
        val pm = a.packageManager
        val collator = java.text.Collator.getInstance()
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo }.distinctBy { it.packageName }.filter { it.packageName != a.packageName }
            .map { App(it.packageName, it.loadLabel(pm).toString(), try { it.loadIcon(pm) } catch (_: Exception) { null }) }
            .sortedWith { x, y -> collator.compare(x.label, y.label) }
    }

    fun show(a: Activity, apps: List<App>, picked: (App) -> Unit) {
        fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
        var shown = apps
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(i: Int) = shown[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup): View {
                val row = old as? LinearLayout ?: LinearLayout(a).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(24), dp(8), dp(24), dp(8))
                    addView(ImageView(a), LinearLayout.LayoutParams(dp(40), dp(40)))
                    addView(TextView(a).apply { textSize = 16f; setPadding(dp(16), 0, 0, 0) })
                }
                (row.getChildAt(0) as ImageView).setImageDrawable(shown[i].icon)
                (row.getChildAt(1) as TextView).text = shown[i].label
                return row
            }
        }
        val search = EditText(a).apply { hint = "Search apps"; isSingleLine = true }
        val list = ListView(a).apply { this.adapter = adapter; divider = null }
        val dialog = AlertDialog.Builder(a).setTitle("Choose an app").setNegativeButton("Cancel", null)
            .setView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(a).apply { setPadding(dp(20), 0, dp(20), 0); addView(search, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) })
                addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            }).create()
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable) { shown = apps.filter { it.label.contains(e.trim(), ignoreCase = true) }; adapter.notifyDataSetChanged() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        list.setOnItemClickListener { _, _, i, _ -> picked(shown[i]); dialog.dismiss() }
        dialog.show()
    }
}
