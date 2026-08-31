package com.imulogger.ui;

import java.awt.Desktop;
import java.io.File;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import com.fazecast.jSerialComm.SerialPort;
import com.imulogger.export.XlsxExporter;
import com.imulogger.mip.MipCommandBuilder;
import com.imulogger.mip.MipParser;
import com.imulogger.model.ImuSample;
import com.imulogger.model.LatestReading;
import com.imulogger.serial.LoggingSession;
import com.imulogger.serial.SerialManager;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.stage.Stage;

/**
 * JavaFX port of the IMU Logger UI (index.html + style.css + the DOM-facing
 * parts of main.js). Business logic (serial I/O, MIP parsing, sampling
 * timers, xlsx export) lives in the mip/serial/export packages; this class
 * only wires it to the UI, same separation of concerns as the original
 * DOM event handlers vs. the worker.
 */
public class MainApp extends Application {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final int LIVE_HISTORY_MAX = 150;

    // --- backend state ---
    private final LatestReading latest = new LatestReading();
    private SerialManager serialManager;
    private LoggingSession loggingSession;
    private File outputDir;

    // --- UI refs ---
    private ComboBox<SerialPort> portCombo;
    private Button btnConnect, btnDisconnect, btnResume, btnStart, btnStop;
    private Circle dotConn, dotStream;
    private Label connText, streamText, portLabel;
    private Label rawBytesLbl, pktCountLbl, errCountLbl, bufCountLbl, countdownLbl, fileCountLbl;
    private TextField sampleMsField, exportMinField, exportSecField, decimationField;
    private TextArea logBox;
    private TableView<ImuSample> previewTable;
    private ListView<File> fileListView;

    private Label[] valueLabels; // ax,ay,az, gx,gy,gz, roll,pitch,yaw — 9 values (mag omitted, not present on
                                 // GX4-15)

    private XYChart.Series<Number, Number> accelX, accelY, accelZ;
    private XYChart.Series<Number, Number> gyroX, gyroY, gyroZ;
    private XYChart.Series<Number, Number> eulerR, eulerP, eulerYaw;
    private int historyTick = 0;

    @Override
    public void start(Stage stage) {
        outputDir = new File(System.getProperty("user.home"), "imu_logger_exports");
        outputDir.mkdirs();

        serialManager = new SerialManager(latest);
        loggingSession = new LoggingSession(latest, buildLoggingCallback());

        BorderPane root = new BorderPane();
        root.setPadding(new Insets(20));
        root.getStyleClass().add("root-pane");

        VBox header = buildHeader();
        BorderPane.setMargin(header, new Insets(0, 0, 16, 0));
        root.setTop(header);

        // Each column scrolls independently so a tall left panel (or a tall
        // right panel once more exported files pile up) never gets clipped
        // by the window height — this is what was cut off in the screenshot.
        ScrollPane leftScroll = wrapInScrollPane(buildLeftPanel());
        ScrollPane rightScroll = wrapInScrollPane(buildRightPanel());

        // Pin the sidebar to a fixed width so the HBox can never squeeze it
        // narrower than its content needs. Previously only the inner VBox had
        // a prefWidth; the ScrollPane wrapping it had none, so when space got
        // tight the HBox shrank the ScrollPane (and fitToWidth shrank the
        // panel with it), clipping the combo box / button text at the
        // viewport edge instead of the intended ellipsis. Only rightScroll
        // grows now; leftScroll stays a constant 340px.
        leftScroll.setMinWidth(340);
        leftScroll.setPrefWidth(340);
        leftScroll.setMaxWidth(340);
        HBox.setHgrow(leftScroll, Priority.NEVER);

        HBox grid = new HBox(16, leftScroll, rightScroll);
        HBox.setHgrow(rightScroll, Priority.ALWAYS);
        root.setCenter(grid);

        Scene scene = new Scene(root, 1280, 860);
        scene.getStylesheets().add(getClass().getResource("/com/imulogger/style.css").toExternalForm());

        stage.setTitle("IMU Logger \u2014 3DM-GX4-15");
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> {
            loggingSession.stop(true);
            serialManager.disconnect();
        });
        stage.setMaximized(true);
        stage.show();

        refreshPorts();
        log("\u0e1e\u0e23\u0e49\u0e2d\u0e21\u0e43\u0e0a\u0e49\u0e07\u0e32\u0e19 \u2014 \u0e40\u0e25\u0e37\u0e2d\u0e01 port \u0e41\u0e25\u0e49\u0e27\u0e01\u0e14 \"\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d\"",
                null);

        // Live UI refresh at a fixed, cheap rate (mirrors the 100ms uiDirty flush in
        // main.js)
        javafx.animation.Timeline uiPump = new javafx.animation.Timeline(
                new javafx.animation.KeyFrame(javafx.util.Duration.millis(100), e -> pumpLiveDisplay()));
        uiPump.setCycleCount(javafx.animation.Animation.INDEFINITE);
        uiPump.play();
    }

    /**
     * Wraps a node in a vertically-scrolling, horizontally-fitted ScrollPane with
     * the app's dark background.
     */
    private ScrollPane wrapInScrollPane(Region content) {
        ScrollPane sp = new ScrollPane(content);
        sp.setFitToWidth(true);
        sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        sp.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        sp.getStyleClass().add("edge-to-edge");
        return sp;
    }

    // ======================================================================
    // UI construction
    // ======================================================================

    private VBox buildHeader() {
        Label title = new Label("IMU LOGGER \u2014 3DM-GX4-15");
        title.getStyleClass().add("app-title");
        Label subtitle = new Label(
                "LORD MicroStrain 3DM-GX4-15 \u00b7 MIP Protocol \u00b7 Java / JavaFX / jSerialComm / Apache POI");
        subtitle.getStyleClass().add("app-subtitle");
        VBox box = new VBox(2, title, subtitle);
        return box;
    }

    private VBox buildLeftPanel() {
        VBox panel = new VBox(0);
        panel.getStyleClass().add("panel");
        panel.setPrefWidth(340);
        panel.setMinWidth(320);

        Label h = sectionTitle("\u0e01\u0e32\u0e23\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d");

        portCombo = new ComboBox<>();
        portCombo.setMaxWidth(Double.MAX_VALUE);
        portCombo.setPromptText("\u2014 \u0e40\u0e25\u0e37\u0e2d\u0e01 serial port \u2014");
        portCombo.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(SerialPort p) {
                return p == null ? "" : p.getSystemPortName() + " \u2014 " + p.getPortDescription();
            }

            @Override
            public SerialPort fromString(String s) {
                return null;
            }
        });

        Button btnRefresh = smallButton("\u21bb \u0e23\u0e35\u0e40\u0e1f\u0e23\u0e0a Port");
        btnRefresh.setOnAction(e -> refreshPorts());

        btnConnect = actionButton("\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d Serial Port", false);
        btnConnect.setOnAction(e -> connect());

        btnDisconnect = actionButton(
                "\u0e15\u0e31\u0e14\u0e01\u0e32\u0e23\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d", true);
        btnDisconnect.getStyleClass().add("stop-btn");
        btnDisconnect.setDisable(true);
        btnDisconnect.setOnAction(e -> disconnect());

        decimationField = new TextField("10");
        btnResume = actionButton("\u0e40\u0e23\u0e34\u0e48\u0e21 Stream (Resume)", false);
        btnResume.setDisable(true);
        btnResume.setOnAction(e -> sendResumeSequence());

        VBox statusBox = new VBox(6);
        dotConn = statusDot();
        connText = new Label("Offline");
        dotStream = statusDot();
        streamText = new Label("No data");
        statusBox.getChildren().addAll(
                statusRow(dotConn, connText),
                statusRow(dotStream, streamText));

        portLabel = new Label(
                "\u2014 \u0e44\u0e21\u0e48\u0e44\u0e14\u0e49\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d \u2014");
        portLabel.getStyleClass().add("dim-label");

        rawBytesLbl = new Label("0");
        pktCountLbl = new Label("0");
        errCountLbl = new Label("0");
        GridPane stats = statGrid(
                "Raw Bytes", rawBytesLbl,
                "Packets", pktCountLbl,
                "Checksum Err", errCountLbl);

        Label h2 = sectionTitle(
                "\u0e15\u0e31\u0e49\u0e07\u0e04\u0e48\u0e32\u0e01\u0e32\u0e23\u0e40\u0e01\u0e47\u0e1a\u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25");
        sampleMsField = labeledField(
                "\u0e0a\u0e48\u0e27\u0e07\u0e2a\u0e38\u0e48\u0e21\u0e15\u0e31\u0e27\u0e2d\u0e22\u0e48\u0e32\u0e07 (ms)",
                "100");
        exportMinField = labeledField("Export \u0e17\u0e38\u0e01 (\u0e19\u0e32\u0e17\u0e35)", "0");
        exportSecField = labeledField("Export \u0e17\u0e38\u0e01 (\u0e27\u0e34\u0e19\u0e32\u0e17\u0e35)", "30");
        VBox sampleMsBox = new VBox(4, fieldCaption(
                "\u0e0a\u0e48\u0e27\u0e07\u0e2a\u0e38\u0e48\u0e21\u0e15\u0e31\u0e27\u0e2d\u0e22\u0e48\u0e32\u0e07 (ms)"),
                sampleMsField);
        VBox exportMinBox = new VBox(4, fieldCaption("Export \u0e17\u0e38\u0e01 (\u0e19\u0e32\u0e17\u0e35)"),
                exportMinField);
        VBox exportSecBox = new VBox(4,
                fieldCaption("Export \u0e17\u0e38\u0e01 (\u0e27\u0e34\u0e19\u0e32\u0e17\u0e35)"), exportSecField);

        btnStart = actionButton(
                "\u25b6 \u0e40\u0e23\u0e34\u0e48\u0e21\u0e40\u0e01\u0e47\u0e1a\u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25",
                true);
        btnStart.setDisable(true);
        btnStart.setOnAction(e -> showLogModeDialog());

        btnStop = actionButton(
                "\u25a0 \u0e2b\u0e22\u0e38\u0e14\u0e40\u0e01\u0e47\u0e1a\u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25", true);
        btnStop.getStyleClass().add("stop-btn");
        btnStop.setDisable(true);
        btnStop.setOnAction(e -> loggingSession.stop(false));

        bufCountLbl = new Label("0");
        countdownLbl = new Label("\u2014");
        fileCountLbl = new Label("0");
        GridPane logStats = statGrid(
                "Buffer", bufCountLbl,
                "Export \u0e43\u0e19", countdownLbl,
                "\u0e44\u0e1f\u0e25\u0e4c\u0e17\u0e35\u0e48\u0e2a\u0e48\u0e07\u0e2d\u0e2d\u0e01", fileCountLbl);

        panel.getChildren().addAll(
                h, portCombo, spacer(4), btnRefresh, btnConnect, btnDisconnect,
                spacer(8), labeledField("Decimation", decimationField), btnResume,
                spacer(10), statusBox, portLabel, stats,
                spacer(14), h2, sampleMsBox, exportMinBox, exportSecBox,
                spacer(6), btnStart, btnStop, logStats);
        panel.setSpacing(6);
        return panel;
    }

    private VBox buildRightPanel() {
        VBox panel = new VBox(14);
        HBox.setHgrow(panel, Priority.ALWAYS);

        // live values + charts, grouped by sensor (matches the reference
        // layout: each sensor gets its own card with its 3 axis values and
        // a small chart directly underneath, instead of one big value grid
        // plus a separate row of charts).
        valueLabels = new Label[9];

        LineChart<Number, Number> accelChart = makeGroupChart();
        LineChart<Number, Number> gyroChart = makeGroupChart();
        LineChart<Number, Number> eulerChart = makeGroupChart();
        setUpSeries(accelChart, ax -> accelX = ax, ay -> accelY = ay, az -> accelZ = az);
        setUpSeries(gyroChart, gx -> gyroX = gx, gy -> gyroY = gy, gz -> gyroZ = gz);
        setUpSeries(eulerChart, r -> eulerR = r, p -> eulerP = p, y -> eulerYaw = y);

        VBox accelGroup = buildSensorGroup("ACCEL (G)", null,
                new String[] { "X", "Y", "Z" }, new int[] { 0, 1, 2 }, accelChart);
        VBox gyroGroup = buildSensorGroup("GYRO (RAD/S)", null,
                new String[] { "X", "Y", "Z" }, new int[] { 3, 4, 5 }, gyroChart);
        VBox eulerGroup = buildSensorGroup("EULER (DEG)", null,
                new String[] { "ROLL", "PITCH", "YAW" }, new int[] { 6, 7, 8 }, eulerChart);

        HBox topRow = new HBox(10, accelGroup, gyroGroup);
        HBox.setHgrow(accelGroup, Priority.ALWAYS);
        HBox.setHgrow(gyroGroup, Priority.ALWAYS);

        HBox bottomRow = new HBox(10, eulerGroup);
        HBox.setHgrow(eulerGroup, Priority.ALWAYS);

        VBox liveSection = new VBox(10, topRow, bottomRow);

        // preview table
        VBox previewPanel = new VBox(10);
        previewPanel.getStyleClass().add("panel");
        previewPanel.getChildren()
                .add(sectionTitle("Preview \u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25\u0e25\u0e48\u0e32\u0e2a\u0e38\u0e14"));
        previewTable = buildPreviewTable();
        previewTable.setPrefHeight(220);
        previewPanel.getChildren().add(previewTable);

        // exported files
        VBox filesPanel = new VBox(10);
        filesPanel.getStyleClass().add("panel");
        filesPanel.getChildren()
                .add(sectionTitle("\u0e44\u0e1f\u0e25\u0e4c\u0e17\u0e35\u0e48 Export \u0e41\u0e25\u0e49\u0e27"));
        fileListView = new ListView<>();
        fileListView.setPrefHeight(140);
        fileListView.getStyleClass().add("file-list");
        fileListView.setCellFactory(lv -> new FileListCell());
        filesPanel.getChildren().add(fileListView);
        Button openFolder = smallButton(
                "\u0e40\u0e1b\u0e34\u0e14\u0e42\u0e1f\u0e25\u0e40\u0e14\u0e2d\u0e23\u0e4c Export");
        openFolder.setOnAction(e -> openInDesktop(outputDir));
        filesPanel.getChildren().add(openFolder);

        // log box
        VBox logPanel = new VBox(10);
        logPanel.getStyleClass().add("panel");
        logPanel.getChildren().add(sectionTitle("Log"));
        logBox = new TextArea();
        logBox.setEditable(false);
        logBox.setPrefHeight(160);
        logBox.getStyleClass().add("log-box");
        logPanel.getChildren().add(logBox);

        panel.getChildren().addAll(liveSection, previewPanel, filesPanel, logPanel);
        return panel;
    }

    // ======================================================================
    // small UI factory helpers
    // ======================================================================

    private Label sectionTitle(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("section-title");
        return l;
    }

    private Region spacer(double h) {
        Region r = new Region();
        r.setPrefHeight(h);
        return r;
    }

    private Button smallButton(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("small-btn");
        b.setMaxWidth(Double.MAX_VALUE);
        return b;
    }

    private Button actionButton(String text, boolean withTopMargin) {
        Button b = new Button(text);
        b.getStyleClass().add("action-btn");
        b.setMaxWidth(Double.MAX_VALUE);
        return b;
    }

    private Circle statusDot() {
        Circle c = new Circle(5);
        c.getStyleClass().add("status-dot-off");
        return c;
    }

    private HBox statusRow(Circle dot, Label label) {
        label.getStyleClass().add("status-text");
        HBox row = new HBox(6, dot, label);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private GridPane statGrid(Object... kv) {
        GridPane g = new GridPane();
        g.setHgap(8);
        g.setVgap(4);
        for (int i = 0; i < kv.length; i += 2) {
            Label k = new Label((String) kv[i]);
            k.getStyleClass().add("dim-label");
            Label v = (Label) kv[i + 1];
            v.getStyleClass().add("acid-label");
            g.add(k, 0, i / 2);
            g.add(v, 1, i / 2);
        }
        return g;
    }

    private TextField labeledField(String label, String defaultValue) {
        TextField tf = new TextField(defaultValue);
        tf.getStyleClass().add("num-field");
        tf.setUserData(label);
        return tf;
    }

    private Label fieldCaption(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("field-label");
        return l;
    }

    private VBox labeledField(String label, TextField field) {
        Label l = new Label(label);
        l.getStyleClass().add("field-label");
        field.getStyleClass().add("num-field");
        return new VBox(4, l, field);
    }

    private static final String[] LINE_COLORS = { "#9dff5c", "#ffb84d", "#ff6b6b" }; // matches default-color0/1/2 in
                                                                                     // style.css

    /**
     * A grouped sensor card like the reference design: a title, an optional
     * "not available" subtitle, one row per axis with its live value, and a
     * small sparkline-style chart underneath (omitted when chart is null,
     * e.g. the magnetometer group on hardware that doesn't have one).
     */
    private VBox buildSensorGroup(String title, String unavailableNote, String[] axisLabels, int[] valueIndices,
            LineChart<Number, Number> chart) {
        VBox panel = new VBox(8);
        panel.getStyleClass().add("panel");
        panel.setMaxWidth(Double.MAX_VALUE);

        panel.getChildren().add(sectionTitle(title));
        if (unavailableNote != null) {
            Label note = new Label(unavailableNote);
            note.getStyleClass().add("dim-label");
            panel.getChildren().add(note);
        }

        VBox rows = new VBox(6);
        for (int i = 0; i < axisLabels.length; i++) {
            Label num = new Label("\u2014");
            num.getStyleClass().add("val-num");
            valueLabels[valueIndices[i]] = num;
            // Color-code each axis row with the same color its line uses in
            // the chart below, so the mapping between line and value is
            // obvious without needing a separate legend widget.
            String color = LINE_COLORS[i % LINE_COLORS.length];
            rows.getChildren().add(axisRow(axisLabels[i], num, chart != null ? color : null));
        }
        panel.getChildren().add(rows);

        if (chart != null) {
            panel.getChildren().add(chart);
        }
        return panel;
    }

    private HBox axisRow(String label, Label valueLabel, String dotColor) {
        HBox row = new HBox(6);
        row.setAlignment(Pos.CENTER_LEFT);
        if (dotColor != null) {
            Region dot = new Region();
            dot.setMinSize(7, 7);
            dot.setMaxSize(7, 7);
            dot.setStyle("-fx-background-color: " + dotColor + "; -fx-background-radius: 4;");
            row.getChildren().add(dot);
        }
        Label l = new Label(label);
        l.getStyleClass().add("val-label");
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        row.getChildren().addAll(l, gap, valueLabel);
        return row;
    }

    /**
     * Minimal sparkline-style chart for embedding inside a sensor group card: no
     * title, no legend, no axis clutter.
     */
    private LineChart<Number, Number> makeGroupChart() {
        NumberAxis xAxis = new NumberAxis();
        xAxis.setTickLabelsVisible(false);
        xAxis.setTickMarkVisible(false);
        xAxis.setOpacity(0.4);
        // NumberAxis defaults to forceZeroInRange=true, which always pins 0
        // into the visible bounds. Since historyTick counts up forever, that
        // stretched the axis to [0, currentTick] instead of tightly framing
        // just the ~150 points actually plotted, squashing the line into a
        // sliver on the right edge. Autorange to the data's own span instead.
        xAxis.setForceZeroInRange(false);
        NumberAxis yAxis = new NumberAxis();
        yAxis.setTickLabelsVisible(false);
        yAxis.setTickMarkVisible(false);
        yAxis.setOpacity(0.4);
        yAxis.setForceZeroInRange(false);
        LineChart<Number, Number> chart = new LineChart<>(xAxis, yAxis);
        chart.setCreateSymbols(false);
        chart.setAnimated(false);
        chart.setLegendVisible(false);
        chart.setPrefHeight(70);
        chart.setMinHeight(70);
        chart.getStyleClass().add("live-chart");
        return chart;
    }

    @FunctionalInterface
    private interface SeriesSetter {
        void set(XYChart.Series<Number, Number> s);
    }

    private void setUpSeries(LineChart<Number, Number> chart, SeriesSetter s1, SeriesSetter s2, SeriesSetter s3) {
        XYChart.Series<Number, Number> a = new XYChart.Series<>();
        XYChart.Series<Number, Number> b = new XYChart.Series<>();
        XYChart.Series<Number, Number> c = new XYChart.Series<>();
        a.setName("x/roll");
        b.setName("y/pitch");
        c.setName("z/yaw");
        chart.getData().addAll(a, b, c);
        s1.set(a);
        s2.set(b);
        s3.set(c);
    }

    private TableView<ImuSample> buildPreviewTable() {
        TableView<ImuSample> table = new TableView<>();
        table.getStyleClass().add("preview-table");
        String[] cols = { "t", "ax", "ay", "az", "gx", "gy", "gz", "roll", "pitch", "yaw" };
        for (String c : cols) {
            TableColumn<ImuSample, String> col = new TableColumn<>(c);
            col.setCellValueFactory(cd -> {
                ImuSample s = cd.getValue();
                String v = switch (c) {
                    case "t" -> TIME_FMT.format(java.time.Instant.ofEpochMilli(s.timestampMs())
                            .atZone(java.time.ZoneId.systemDefault()).toLocalTime());
                    case "ax" -> ImuSample.fmt(s.ax());
                    case "ay" -> ImuSample.fmt(s.ay());
                    case "az" -> ImuSample.fmt(s.az());
                    case "gx" -> ImuSample.fmt(s.gx());
                    case "gy" -> ImuSample.fmt(s.gy());
                    case "gz" -> ImuSample.fmt(s.gz());
                    case "roll" -> ImuSample.fmt(s.roll());
                    case "pitch" -> ImuSample.fmt(s.pitch());
                    case "yaw" -> ImuSample.fmt(s.yaw());
                    default -> "";
                };
                return new javafx.beans.property.SimpleStringProperty(v);
            });
            col.setPrefWidth(70);
            table.getColumns().add(col);
        }
        return table;
    }

    // ======================================================================
    // Serial connection actions
    // ======================================================================

    private void refreshPorts() {
        portCombo.getItems().setAll(SerialManager.listPorts());
        if (!portCombo.getItems().isEmpty())
            portCombo.getSelectionModel().selectFirst();
    }

    private void connect() {
        SerialPort selected = portCombo.getValue();
        if (selected == null) {
            log("\u0e01\u0e23\u0e38\u0e13\u0e32\u0e40\u0e25\u0e37\u0e2d\u0e01 serial port \u0e01\u0e48\u0e2d\u0e19",
                    "err");
            return;
        }
        try {
            serialManager.connect(selected, buildSerialCallback());
            dotConn.getStyleClass().setAll("status-dot-on");
            connText.setText("Connected @115200");
            portLabel.setText(serialManager.portInfo());
            log("\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d serial port \u0e2a\u0e33\u0e40\u0e23\u0e47\u0e08 (115200 baud)",
                    "ok");
            btnConnect.setDisable(true);
            btnDisconnect.setDisable(false);
            btnResume.setDisable(false);
            btnStart.setDisable(false);
        } catch (Exception e) {
            log("\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d\u0e44\u0e21\u0e48\u0e2a\u0e33\u0e40\u0e23\u0e47\u0e08: "
                    + e.getMessage(), "err");
        }
    }

    private void disconnect() {
        loggingSession.stop(true);
        serialManager.disconnect();
        dotConn.getStyleClass().setAll("status-dot-off");
        connText.setText("Offline");
        dotStream.getStyleClass().setAll("status-dot-off");
        streamText.setText("No data");
        portLabel.setText(
                "\u2014 \u0e44\u0e21\u0e48\u0e44\u0e14\u0e49\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d \u2014");
        btnConnect.setDisable(false);
        btnDisconnect.setDisable(true);
        btnResume.setDisable(true);
        btnStart.setDisable(true);
        log("\u0e15\u0e31\u0e14\u0e01\u0e32\u0e23\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d\u0e41\u0e25\u0e49\u0e27",
                null);
    }

    /**
     * Full start-streaming sequence: Resume -> Set Message Format -> Enable Stream.
     */
    private void sendResumeSequence() {
        int decimation;
        try {
            decimation = Math.max(1, Integer.parseInt(decimationField.getText().trim()));
        } catch (NumberFormatException e) {
            decimation = 10;
        }
        final int dec = decimation;
        new Thread(() -> {
            try {
                serialManager.sendCommand(MipCommandBuilder.resumeCommand());
                Platform.runLater(() -> log(
                        "\u0e2a\u0e48\u0e07\u0e04\u0e33\u0e2a\u0e31\u0e48\u0e07 Resume \u0e41\u0e25\u0e49\u0e27 (\u0e23\u0e2d ACK/NACK \u0e43\u0e19 log)",
                        "ok"));
                Thread.sleep(150);
                serialManager.sendCommand(MipCommandBuilder.setImuMessageFormatCommand(dec));
                Platform.runLater(() -> log(
                        "\u0e2a\u0e48\u0e07\u0e04\u0e33\u0e2a\u0e31\u0e48\u0e07 Set IMU Message Format \u0e41\u0e25\u0e49\u0e27",
                        "ok"));
                Thread.sleep(150);
                serialManager.sendCommand(MipCommandBuilder.enableImuStreamCommand());
                Platform.runLater(() -> log(
                        "\u0e2a\u0e48\u0e07\u0e04\u0e33\u0e2a\u0e31\u0e48\u0e07 Enable IMU Data Stream \u0e41\u0e25\u0e49\u0e27",
                        "ok"));
            } catch (Exception e) {
                Platform.runLater(() -> log(
                        "\u0e2a\u0e48\u0e07\u0e04\u0e33\u0e2a\u0e31\u0e48\u0e07\u0e44\u0e21\u0e48\u0e2a\u0e33\u0e40\u0e23\u0e47\u0e08: "
                                + e.getMessage(),
                        "err"));
            }
        }, "mip-resume-sequence").start();
    }

    private SerialManager.Callback buildSerialCallback() {
        return new SerialManager.Callback() {
            @Override
            public void onChunk(long totalRawBytes, long packetCount, long checksumErrCount,
                    boolean latestTouched, List<MipParser.LogLine> logs) {
                Platform.runLater(() -> {
                    rawBytesLbl.setText(String.valueOf(totalRawBytes));
                    pktCountLbl.setText(String.valueOf(packetCount));
                    errCountLbl.setText(String.valueOf(checksumErrCount));
                    for (MipParser.LogLine l : logs)
                        log(l.message(), l.cls());
                });
            }

            @Override
            public void onDescriptorSet(int descSet) {
                // logged via onChunk's logs already
            }

            @Override
            public void onReadError(String message, boolean isOverrun) {
                Platform.runLater(() -> {
                    log((isOverrun
                            ? "\u0e2d\u0e48\u0e32\u0e19\u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25\u0e1c\u0e34\u0e14\u0e1e\u0e25\u0e32\u0e14 (Buffer overrun): "
                            : "\u0e2d\u0e48\u0e32\u0e19\u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25\u0e1c\u0e34\u0e14\u0e1e\u0e25\u0e32\u0e14: ")
                            + message, "err");
                    if (serialManager.isConnected()) {
                        dotConn.getStyleClass().setAll("status-dot-off");
                        connText.setText("Disconnected (error)");
                        dotStream.getStyleClass().setAll("status-dot-off");
                        streamText.setText("No data");
                        btnConnect.setDisable(false);
                        btnDisconnect.setDisable(true);
                        btnResume.setDisable(true);
                        btnStart.setDisable(true);
                        loggingSession.stop(true);
                    }
                });
            }
        };
    }

    // ======================================================================
    // Logging session (sampling + export)
    // ======================================================================

    private void showLogModeDialog() {
        Alert dialog = new Alert(Alert.AlertType.NONE);
        dialog.setTitle(
                "\u0e40\u0e25\u0e37\u0e2d\u0e01\u0e42\u0e2b\u0e21\u0e14\u0e01\u0e32\u0e23\u0e40\u0e01\u0e47\u0e1a\u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25");
        dialog.setHeaderText(
                "\u0e15\u0e49\u0e2d\u0e07\u0e01\u0e32\u0e23\u0e40\u0e01\u0e47\u0e1a\u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25\u0e41\u0e1a\u0e1a\u0e43\u0e14?");
        ButtonType continuous = new ButtonType("\u0e15\u0e48\u0e2d\u0e40\u0e19\u0e37\u0e48\u0e2d\u0e07");
        ButtonType single = new ButtonType("\u0e04\u0e23\u0e31\u0e49\u0e07\u0e40\u0e14\u0e35\u0e22\u0e27");
        ButtonType cancel = ButtonType.CANCEL;
        dialog.getButtonTypes().setAll(continuous, single, cancel);

        dialog.showAndWait().ifPresent(choice -> {
            if (choice == continuous)
                beginLogging(LoggingSession.Mode.CONTINUOUS);
            else if (choice == single)
                beginLogging(LoggingSession.Mode.SINGLE);
        });
    }

    private void beginLogging(LoggingSession.Mode mode) {
        int sampleMs = parseIntOr(sampleMsField.getText(), 100);
        int exportMin = parseIntOr(exportMinField.getText(), 0);
        int exportSec = parseIntOr(exportSecField.getText(), 30);

        loggingSession.begin(mode, sampleMs, exportMin, exportSec);

        btnStart.setDisable(true);
        btnStop.setDisable(false);
        sampleMsField.setDisable(true);
        exportMinField.setDisable(true);
        exportSecField.setDisable(true);

        String modeLabel = mode == LoggingSession.Mode.CONTINUOUS
                ? "\u0e15\u0e48\u0e2d\u0e40\u0e19\u0e37\u0e48\u0e2d\u0e07"
                : "\u0e04\u0e23\u0e31\u0e49\u0e07\u0e40\u0e14\u0e35\u0e22\u0e27";
        log("\u0e40\u0e23\u0e34\u0e48\u0e21\u0e40\u0e01\u0e47\u0e1a\u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25\u0e41\u0e1a\u0e1a "
                + modeLabel + " \u0e17\u0e38\u0e01 " + sampleMs + " ms", "ok");
    }

    private int parseIntOr(String s, int fallback) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private LoggingSession.Callback buildLoggingCallback() {
        return new LoggingSession.Callback() {
            @Override
            public void onSample(ImuSample sample, int bufferedCount) {
                Platform.runLater(() -> {
                    bufCountLbl.setText(String.valueOf(bufferedCount));
                    previewTable.getItems().add(sample);
                    while (previewTable.getItems().size() > 15)
                        previewTable.getItems().remove(0);
                });
            }

            @Override
            public void onExportDue(List<ImuSample> bufferSnapshot) {
                new Thread(() -> {
                    try {
                        File f = XlsxExporter.export(bufferSnapshot, outputDir);
                        Platform.runLater(() -> {
                            fileListView.getItems().add(0, f);
                            fileCountLbl.setText(String.valueOf(fileListView.getItems().size()));
                            log("\u0e2a\u0e48\u0e07\u0e2d\u0e2d\u0e01\u0e44\u0e1f\u0e25\u0e4c " + f.getName()
                                    + " \u0e41\u0e25\u0e49\u0e27 (" + bufferSnapshot.size() + " \u0e41\u0e16\u0e27)",
                                    "ok");
                        });
                    } catch (Exception e) {
                        Platform.runLater(() -> log(
                                "Export \u0e25\u0e49\u0e21\u0e40\u0e2b\u0e25\u0e27: " + e.getMessage(), "err"));
                    }
                }, "xlsx-exporter").start();
            }

            @Override
            public void onCountdownTick(double secondsRemaining) {
                Platform.runLater(() -> countdownLbl.setText(String.format("%.1f s", secondsRemaining)));
            }

            @Override
            public void onStopped(int leftoverCount) {
                Platform.runLater(() -> {
                    btnStart.setDisable(!serialManager.isConnected());
                    btnStop.setDisable(true);
                    sampleMsField.setDisable(false);
                    exportMinField.setDisable(false);
                    exportSecField.setDisable(false);
                    countdownLbl.setText("\u2014");
                    log(leftoverCount > 0
                            ? "\u0e2b\u0e22\u0e38\u0e14\u0e40\u0e01\u0e47\u0e1a\u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25 \u2014 export \u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25\u0e17\u0e35\u0e48\u0e40\u0e2b\u0e25\u0e37\u0e2d "
                                    + leftoverCount
                                    + " \u0e41\u0e16\u0e27\u0e01\u0e48\u0e2d\u0e19\u0e2b\u0e22\u0e38\u0e14"
                            : "\u0e2b\u0e22\u0e38\u0e14\u0e40\u0e01\u0e47\u0e1a\u0e02\u0e49\u0e2d\u0e21\u0e39\u0e25\u0e41\u0e25\u0e49\u0e27",
                            null);
                });
            }
        };
    }

    // ======================================================================
    // live display pump (values grid + charts), ~10Hz like the JS version
    // ======================================================================

    private void pumpLiveDisplay() {
        if (Double.isNaN(latest.ax) && Double.isNaN(latest.gx) && Double.isNaN(latest.roll))
            return;

        double[] vals = {
                latest.ax, latest.ay, latest.az,
                latest.gx, latest.gy, latest.gz,
                latest.roll, latest.pitch, latest.yaw
        };
        for (int i = 0; i < vals.length; i++) {
            valueLabels[i].setText(Double.isNaN(vals[i]) ? "\u2014" : String.format("%.6f", vals[i]));
        }

        dotStream.getStyleClass().setAll("status-dot-on");
        streamText.setText("Streaming");

        int t = historyTick++;
        pushPoint(accelX, t, latest.ax);
        pushPoint(accelY, t, latest.ay);
        pushPoint(accelZ, t, latest.az);
        pushPoint(gyroX, t, latest.gx);
        pushPoint(gyroY, t, latest.gy);
        pushPoint(gyroZ, t, latest.gz);
        pushPoint(eulerR, t, latest.roll);
        pushPoint(eulerP, t, latest.pitch);
        pushPoint(eulerYaw, t, latest.yaw);
    }

    private void pushPoint(XYChart.Series<Number, Number> series, int t, double v) {
        if (series == null || Double.isNaN(v))
            return;
        series.getData().add(new XYChart.Data<>(t, v));
        while (series.getData().size() > LIVE_HISTORY_MAX)
            series.getData().remove(0);
    }

    // ======================================================================
    // misc
    // ======================================================================

    private void log(String msg, String cls) {
        String t = TIME_FMT.format(LocalTime.now());
        logBox.appendText("[" + t + "] " + msg + "\n");
    }

    private void openInDesktop(File file) {
        try {
            if (Desktop.isDesktopSupported())
                Desktop.getDesktop().open(file);
        } catch (Exception e) {
            log("\u0e40\u0e1b\u0e34\u0e14\u0e44\u0e21\u0e48\u0e2a\u0e33\u0e40\u0e23\u0e47\u0e08: " + e.getMessage(),
                    "err");
        }
    }

    private static class FileListCell extends ListCell<File> {
        @Override
        protected void updateItem(File file, boolean empty) {
            super.updateItem(file, empty);
            if (empty || file == null) {
                setText(null);
                setGraphic(null);
                return;
            }
            HBox row = new HBox(8);
            row.setAlignment(Pos.CENTER_LEFT);
            Label name = new Label(file.getName());
            name.getStyleClass().add("file-name");
            HBox.setHgrow(name, Priority.ALWAYS);
            Button open = new Button("\u0e40\u0e1b\u0e34\u0e14");
            open.getStyleClass().add("small-btn");
            open.setOnAction(e -> {
                try {
                    if (Desktop.isDesktopSupported())
                        Desktop.getDesktop().open(file);
                } catch (Exception ignored) {
                }
            });
            row.getChildren().addAll(name, open);
            setGraphic(row);
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
