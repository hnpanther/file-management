package com.hnp.filemanagement.shared.util;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ExcelWorkbookBuilderTest {

    @Test
    @DisplayName("what a spreadsheet would take for a formula is guarded, behind white space too; a dash and a number are not (issue 160)")
    void guardsFormulas() {
        for (String formula : List.of("=1+1", "+1", "@SUM(A1)", "-HYPERLINK(\"x\")", "\t=1+1", " =1", "\r\n@x", "-1+cmd|x")) {
            assertThat(ExcelWorkbookBuilder.guardFormula(formula)).as(formula).isEqualTo("'" + formula);
        }
        for (String plain : List.of("", "-", "-5", "-1,234.5", "متن", "a=b", "V1")) {
            assertThat(ExcelWorkbookBuilder.guardFormula(plain)).as(plain).isEqualTo(plain);
        }
    }

    @Test
    @DisplayName("a sheet longer than what is kept in memory is written whole, its headers guarded too")
    void aLongSheet() throws Exception {
        byte[] bytes = ExcelWorkbookBuilder.singleSheet("گزارش", List.of("نام", "=x"),
                IntStream.range(0, 1_500).mapToObj(i -> List.of("ردیف " + i, "=" + i)).toList());
        // As the import of people reads one: a file whose parts are all marked as larger than 4 GB is refused there.
        try (var zip = new java.util.zip.ZipInputStream(new ByteArrayInputStream(bytes))) {
            while (zip.getNextEntry() != null) {
                zip.readAllBytes();
            }
        }
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(1_500);
            assertThat(sheet.getRow(0).getCell(1).getStringCellValue()).isEqualTo("'=x");
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("ردیف 0");
            assertThat(sheet.getRow(1_500).getCell(1).getStringCellValue()).isEqualTo("'=1499");
            assertThat(sheet.isRightToLeft()).isTrue();
        }
    }
}
