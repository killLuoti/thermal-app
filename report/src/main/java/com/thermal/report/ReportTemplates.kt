package com.thermal.report

val REPORT_TEMPLATES: List<ReportTemplate> = listOf(
    ReportTemplate(
        id = "standard",
        name = "Standard",
        json = """{"id":"standard","name":"Standard","format":"pdf","images":5,"measurements":["Temperature table","Anomaly list"]}"""
    ),
    ReportTemplate(
        id = "compact",
        name = "Compact",
        json = """{"id":"compact","name":"Compact","format":"pdf","images":5,"measurements":["Temperature table","Anomaly list"],"detail":"compact"}"""
    ),
    ReportTemplate(
        id = "detailed",
        name = "Detailed",
        json = """{"id":"detailed","name":"Detailed","format":"pdf","images":5,"measurements":["Temperature table","Anomaly list"],"detail":"detailed","includeRawFrames":true}"""
    )
)
