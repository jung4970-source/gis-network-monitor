package xyz.jigproject.geopulse.excel;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.util.*;

/**
 * Reflection (@ExcelColumn) + Apache POI SXSSFWorkbook streaming multi-sheet exporter.
 * Keeps heap memory bounded even for large operational reports.
 */
public class StreamingExcelExporter {

    private final SXSSFWorkbook workbook;
    private final CellStyle headerStyle;
    private final CellStyle bodyStyle;

    public StreamingExcelExporter() {
        this.workbook = new SXSSFWorkbook(100);
        this.workbook.setCompressTempFiles(true);

        this.headerStyle = workbook.createCellStyle();
        Font headerFont = workbook.createFont();
        headerFont.setBold(true);
        headerFont.setColor(IndexedColors.WHITE.getIndex());
        this.headerStyle.setFont(headerFont);
        this.headerStyle.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
        this.headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        this.headerStyle.setAlignment(HorizontalAlignment.CENTER);
        this.headerStyle.setBorderBottom(BorderStyle.THIN);

        this.bodyStyle = workbook.createCellStyle();
        this.bodyStyle.setBorderBottom(BorderStyle.HAIR);
    }

    public <T> void addSheet(String sheetName, List<T> rows, Class<T> dtoClass) {
        Sheet sheet = workbook.createSheet(sheetName);
        List<Field> fields = extractAnnotatedFields(dtoClass);

        Row headerRow = sheet.createRow(0);
        for (int c = 0; c < fields.size(); c++) {
            ExcelColumn meta = fields.get(c).getAnnotation(ExcelColumn.class);
            Cell cell = headerRow.createCell(c);
            cell.setCellValue(meta.header());
            cell.setCellStyle(headerStyle);
            sheet.setColumnWidth(c, Math.max(14, meta.header().length() * 2 + 6) * 256);
        }

        int rIdx = 1;
        for (T item : rows) {
            Row row = sheet.createRow(rIdx++);
            for (int c = 0; c < fields.size(); c++) {
                Cell cell = row.createCell(c);
                cell.setCellStyle(bodyStyle);
                try {
                    Object val = fields.get(c).get(item);
                    if (val instanceof Number) {
                        cell.setCellValue(((Number) val).doubleValue());
                    } else {
                        cell.setCellValue(val == null ? "" : String.valueOf(val));
                    }
                } catch (IllegalAccessException ignored) {
                    cell.setCellValue("");
                }
            }
        }
    }

    private List<Field> extractAnnotatedFields(Class<?> clazz) {
        List<Field> result = new ArrayList<>();
        for (Field f : clazz.getDeclaredFields()) {
            if (f.isAnnotationPresent(ExcelColumn.class)) {
                f.setAccessible(true);
                result.add(f);
            }
        }
        result.sort(Comparator.comparingInt(f -> f.getAnnotation(ExcelColumn.class).order()));
        return result;
    }

    public void writeAndClose(OutputStream out) throws IOException {
        try {
            workbook.write(out);
            out.flush();
        } finally {
            workbook.dispose();
            workbook.close();
        }
    }
}
