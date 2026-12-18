package com.thermal.app

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import com.thermal.report.ReportGenerator
import com.thermal.report.ReportInput
import java.io.File

class ReportViewModel : ViewModel() {
    fun generate(context: Context, input: ReportInput): File? {
        val t0 = System.currentTimeMillis()
        val f = ReportGenerator().generate(context, input)
        val dt = System.currentTimeMillis() - t0
        Log.i("ReportViewModel", "report generated in ${dt}ms -> ${f?.absolutePath} (${f?.length()} bytes)")
        return f
    }
}
