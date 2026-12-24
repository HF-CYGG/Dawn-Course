package com.dawncourse.feature.import_module

/** 样例形态由有限选项确定，生成器不接收网页或导入数据。 */
internal enum class ImportExampleFormat {
    TABLE,
    JSON,
}

/** 固定的虚构课程结构可以在发送前完整预览。 */
internal fun syntheticImportExample(format: ImportExampleFormat): String = when (format) {
    ImportExampleFormat.TABLE -> """
        <table>
          <tr><th>课程</th><th>周次</th><th>节次</th><th>教师</th><th>地点</th></tr>
          <tr><td>示例课程甲</td><td>1-8周</td><td>周一第1-2节</td><td>示例教师</td><td>示例教室</td></tr>
        </table>
    """.trimIndent()
    ImportExampleFormat.JSON -> """
        {
          "courses": [
            {
              "name": "示例课程甲",
              "teacher": "示例教师",
              "location": "示例教室",
              "dayOfWeek": 1,
              "startSection": 1,
              "duration": 2,
              "startWeek": 1,
              "endWeek": 8
            }
          ]
        }
    """.trimIndent()
}
