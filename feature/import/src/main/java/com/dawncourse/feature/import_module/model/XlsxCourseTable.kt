package com.dawncourse.feature.import_module.model

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2

private const val MAX_UNZIPPED_BYTES = 16 * 1024 * 1024
private const val MAX_ZIP_ENTRIES = 256
private const val MAX_SHARED_STRINGS = 32_000
private const val MAX_CELL_CHARS = 4_096
private const val WORKBOOK_CONTENT_TYPE =
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"

/** 读普通 XLSX 的首个工作表。XML 及其关系文件均只从当前 ZIP 内读取。 */
internal fun readXlsxCourseTable(bytes: ByteArray): List<List<String>> = try {
    val parts = mutableMapOf<String, ByteArray>()
    var remaining = MAX_UNZIPPED_BYTES
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        var count = 0
        while (true) {
            val entry = zip.nextEntry ?: break
            if (++count > MAX_ZIP_ENTRIES) throw LocalImportException("XLSX 包含过多文件，请另存单表后重试")
            val part = zip.readImportBytes(remaining)
            remaining -= part.size
            if (!entry.isDirectory && (entry.name.startsWith("xl/") || entry.name == "[Content_Types].xml")) {
                if (parts.put(entry.name, part) != null) throw SAXException("duplicate part")
            }
        }
    }
    fun requiredPart(path: String): ByteArray = parts[path] ?: throw SAXException("missing part")
    var ordinaryWorkbook = false
    readCourseXml(requiredPart("[Content_Types].xml"), object : DefaultHandler2() {
        override fun startElement(uri: String, name: String, qName: String, attributes: Attributes) {
            if (name == "Override" && attributes.getValue("PartName") == "/xl/workbook.xml" &&
                attributes.getValue("ContentType") == WORKBOOK_CONTENT_TYPE
            ) ordinaryWorkbook = true
        }
    })
    if (!ordinaryWorkbook) throw LocalImportException("请选择普通 .xlsx，请先去除宏或取消文件加密")

    var firstSheetId: String? = null
    readCourseXml(requiredPart("xl/workbook.xml"), object : DefaultHandler2() {
        override fun startElement(uri: String, name: String, qName: String, attributes: Attributes) {
            if (name == "sheet" && firstSheetId == null) {
                firstSheetId = attributes.getValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                    ?: attributes.getValue("http://purl.oclc.org/ooxml/officeDocument/relationships", "id")
                    ?: throw SAXException("missing sheet id")
            }
        }
    })
    var sheetPath: String? = null
    var stringPath: String? = null
    readCourseXml(requiredPart("xl/_rels/workbook.xml.rels"), object : DefaultHandler2() {
        override fun startElement(uri: String, name: String, qName: String, attributes: Attributes) {
            if (name != "Relationship") return
            val type = attributes.getValue("Type").orEmpty()
            val isSheet = firstSheetId != null && attributes.getValue("Id") == firstSheetId &&
                type.endsWith("/worksheet")
            val isStrings = type.endsWith("/sharedStrings")
            if (!isSheet && !isStrings) return
            val target = attributes.getValue("Target").orEmpty()
            val path = if (target.startsWith('/')) target.removePrefix("/") else "xl/$target"
            if (attributes.getValue("TargetMode").equals("External", ignoreCase = true) ||
                !path.startsWith("xl/") || !Regex("""xl/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_.-]+\.xml""").matches(path)
            ) throw SAXException("invalid relationship")
            if (isSheet) sheetPath = path
            if (isStrings) stringPath = path
        }
    })
    val shared = stringPath?.let { path ->
        val handler = SharedCourseStrings()
        readCourseXml(requiredPart(path), handler)
        handler.values
    }.orEmpty()
    val sheet = CourseSheetRows(shared)
    readCourseXml(requiredPart(sheetPath ?: throw SAXException("missing worksheet")), sheet)
    sheet.rows
} catch (_: SAXException) {
    throw LocalImportException("XLSX 结构无效，请用 Excel 或 WPS 另存为普通 .xlsx，把课表放在首个工作表")
} catch (_: IOException) {
    throw LocalImportException("无法读取 XLSX，请重新保存文件后重试")
} catch (_: ParserConfigurationException) {
    throw LocalImportException("设备无法安全读取 XLSX，请另存为 CSV UTF-8 后导入")
}

/** 禁止 DTD 和外部实体。Android 和 JVM 的 SAX 都支持词法处理器。 */
private fun readCourseXml(bytes: ByteArray, handler: DefaultHandler2) {
    val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
    val reader = factory.newSAXParser().xmlReader
    reader.setFeature("http://xml.org/sax/features/external-general-entities", false)
    reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
    reader.setProperty("http://xml.org/sax/properties/lexical-handler", object : DefaultHandler2() {
        override fun startDTD(name: String?, publicId: String?, systemId: String?) {
            throw SAXException("DTD is not allowed")
        }
    })
    reader.setEntityResolver { _, _ -> throw SAXException("external entity is not allowed") }
    reader.contentHandler = handler
    reader.parse(InputSource(ByteArrayInputStream(bytes)))
}

private fun StringBuilder.appendCell(chars: CharArray, start: Int, length: Int) {
    if (length > MAX_CELL_CHARS - this.length) throw LocalImportException("表格有过长的单元格，请仅保留课表字段")
    append(chars, start, length)
}

/** 一个 shared string 可以包含多个富文本片段；拼接可见文字，忽略拼音注音。 */
private class SharedCourseStrings : DefaultHandler2() {
    val values = mutableListOf<String>()
    private val text = StringBuilder()
    private var inText = false
    private var phonetic = false

    override fun startElement(uri: String, name: String, qName: String, attributes: Attributes) {
        if (name == "si") text.clear()
        if (name == "rPh") phonetic = true
        if (name == "t" && !phonetic) inText = true
    }

    override fun characters(chars: CharArray, start: Int, length: Int) {
        if (inText) text.appendCell(chars, start, length)
    }

    override fun endElement(uri: String, name: String, qName: String) {
        if (name == "t") inText = false
        if (name == "rPh") phonetic = false
        if (name == "si") {
            if (values.size == MAX_SHARED_STRINGS) throw SAXException("too many shared strings")
            values += text.toString()
        }
    }
}

/** 不执行公式，仅读取缓存值。单元格坐标用于保留中间的空列。 */
private class CourseSheetRows(private val shared: List<String>) : DefaultHandler2() {
    val rows = mutableListOf<List<String>>()
    private val row = mutableListOf<String>()
    private val text = StringBuilder()
    private var column = -1
    private var cellType = ""
    private var inRow = false
    private var inText = false
    private var phonetic = false

    override fun startElement(uri: String, name: String, qName: String, attributes: Attributes) {
        when (name) {
            "row" -> {
                if (rows.size == MAX_IMPORT_ROWS + 1) throw LocalImportException("XLSX 行数超过上限，请拆分课表")
                inRow = true
                row.clear()
            }
            "c" -> if (inRow) {
                val reference = attributes.getValue("r")
                column = if (reference == null) row.size else parseColumn(reference)
                if (column !in row.size until MAX_IMPORT_COLUMNS) throw SAXException("invalid cell column")
                cellType = attributes.getValue("t").orEmpty()
                text.clear()
            }
            "rPh" -> phonetic = true
            "v" -> inText = column >= 0 && cellType != "inlineStr"
            "t" -> inText = column >= 0 && cellType == "inlineStr" && !phonetic
        }
    }

    override fun characters(chars: CharArray, start: Int, length: Int) {
        if (inText) text.appendCell(chars, start, length)
    }

    override fun endElement(uri: String, name: String, qName: String) {
        when (name) {
            "rPh" -> phonetic = false
            "v", "t" -> inText = false
            "c" -> if (column >= 0) {
                while (row.size < column) row += ""
                row += if (cellType == "s") {
                    val index = text.toString().trim().toIntOrNull() ?: throw SAXException("invalid string index")
                    shared.getOrNull(index) ?: throw SAXException("unknown shared string")
                } else if (cellType == "e") "" else text.toString()
                column = -1
            }
            "row" -> {
                inRow = false
                rows += row.toList()
            }
        }
    }

    private fun parseColumn(reference: String): Int {
        val match = Regex("([A-Z]{1,3})[1-9][0-9]{0,6}").matchEntire(reference)
            ?: throw SAXException("invalid cell reference")
        return match.groupValues[1].fold(0) { value, char -> value * 26 + (char - 'A' + 1) } - 1
    }
}
