package com.imulogger.export;

import com.imulogger.model.ImuSample;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xddf.usermodel.chart.*;
import org.apache.poi.xssf.usermodel.XSSFChart;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.ss.util.CellRangeAddress;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Builds an .xlsx workbook from a batch of samples: a "Data" sheet with all
 * columns, plus native (cell-linked, editable) Excel line charts for
 * Accel/Gyro/Euler on a "Chart" sheet — using Apache POI's chart API
 * instead of the hand-written chart-XML/ZIP builder from main.js.
 */
public final class XlsxExporter {

    private XlsxExporter() {}

    private static final String[] HEADERS = {
            "t_ms", "elapsed_s",
            "ax", "ay", "az",
            "gx", "gy", "gz",
            "roll_deg", "pitch_deg", "yaw_deg"
    };

    /** Builds and writes the workbook to disk, returning the file. */
    public static File export(List<ImuSample> samples, File outputDir) throws IOException {
        if (samples.isEmpty()) throw new IllegalArgumentException("no samples to export");

        String stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss")
                .withZone(ZoneId.systemDefault())
                .format(Instant.now());
        File outFile = new File(outputDir, "imu_3dmgx4_" + stamp + ".xlsx");

        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XSSFSheet dataSheet = wb.createSheet("Data");
            writeDataSheet(dataSheet, samples);

            XSSFSheet chartSheet = wb.createSheet("Chart");
            writeCharts(wb, chartSheet, dataSheet, samples.size());

            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                wb.write(fos);
            }
        }
        return outFile;
    }

    private static void writeDataSheet(XSSFSheet sheet, List<ImuSample> samples) {
        Row header = sheet.createRow(0);
        for (int c = 0; c < HEADERS.length; c++) {
            header.createCell(c).setCellValue(HEADERS[c]);
        }

        long t0 = samples.get(0).timestampMs();
        int r = 1;
        for (ImuSample s : samples) {
            Row row = sheet.createRow(r++);
            putLong(row, 0, s.timestampMs());
            putDouble(row, 1, (s.timestampMs() - t0) / 1000.0);
            putDouble(row, 2, s.ax());
            putDouble(row, 3, s.ay());
            putDouble(row, 4, s.az());
            putDouble(row, 5, s.gx());
            putDouble(row, 6, s.gy());
            putDouble(row, 7, s.gz());
            putDouble(row, 8, s.roll());
            putDouble(row, 9, s.pitch());
            putDouble(row, 10, s.yaw());
        }

        for (int c = 0; c < HEADERS.length; c++) {
            sheet.autoSizeColumn(c);
        }
        sheet.createFreezePane(0, 1);
    }

    private static void putLong(Row row, int col, long v) {
        row.createCell(col).setCellValue(v);
    }

    private static void putDouble(Row row, int col, Double v) {
        Cell cell = row.createCell(col);
        if (v == null) {
            cell.setBlank();
        } else {
            cell.setCellValue(v);
        }
    }

    /** Three native line charts (Accel / Gyro / Euler), each linked to the Data sheet's cells. */
    private static void writeCharts(XSSFWorkbook wb, XSSFSheet chartSheet, XSSFSheet dataSheet, int rowCount) {
        int lastRow = rowCount; // 0-indexed header + rowCount data rows -> last data row index = rowCount

        addLineChart(wb, chartSheet, dataSheet, "Accelerometer (g)", 0, 0, 16, 20,
                new int[]{2, 3, 4}, new String[]{"ax", "ay", "az"}, lastRow);

        addLineChart(wb, chartSheet, dataSheet, "Gyroscope (deg/s)", 0, 21, 16, 41,
                new int[]{5, 6, 7}, new String[]{"gx", "gy", "gz"}, lastRow);

        addLineChart(wb, chartSheet, dataSheet, "Euler (deg)", 0, 42, 16, 62,
                new int[]{8, 9, 10}, new String[]{"roll", "pitch", "yaw"}, lastRow);
    }

    private static void addLineChart(XSSFWorkbook wb, XSSFSheet chartSheet, XSSFSheet dataSheet,
                                       String title, int col1, int row1, int col2, int row2,
                                       int[] valueCols, String[] seriesNames, int lastRow) {
        XSSFDrawing drawing = chartSheet.createDrawingPatriarch();
        var anchor = drawing.createAnchor(0, 0, 0, 0, col1, row1, col2, row2);

        XSSFChart chart = drawing.createChart(anchor);
        chart.setTitleText(title);
        chart.setTitleOverlay(false);

        XDDFChartLegend legend = chart.getOrAddLegend();
        legend.setPosition(LegendPosition.BOTTOM);

        XDDFCategoryAxis xAxis = chart.createCategoryAxis(AxisPosition.BOTTOM);
        xAxis.setTitle("elapsed_s");
        XDDFValueAxis yAxis = chart.createValueAxis(AxisPosition.LEFT);
        yAxis.setTitle(title);
        yAxis.setCrosses(AxisCrosses.AUTO_ZERO);

        XDDFDataSource<Double> xData = XDDFDataSourcesFactory.fromNumericCellRange(
                dataSheet, new CellRangeAddress(1, lastRow, 1, 1)); // elapsed_s column

        XDDFLineChartData lineChart = (XDDFLineChartData) chart.createData(ChartTypes.LINE, xAxis, yAxis);

        for (int i = 0; i < valueCols.length; i++) {
            XDDFNumericalDataSource<Double> yData = XDDFDataSourcesFactory.fromNumericCellRange(
                    dataSheet, new CellRangeAddress(1, lastRow, valueCols[i], valueCols[i]));
            XDDFLineChartData.Series series =
                    (XDDFLineChartData.Series) lineChart.addSeries(xData, yData);
            series.setTitle(seriesNames[i], null);
            series.setSmooth(false);
            series.setMarkerStyle(MarkerStyle.NONE);
        }

        chart.plot(lineChart);
    }
}
