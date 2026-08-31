package com.imulogger.ui;

/**
 * Indirection required so a shaded (fat) jar can be run with `java -jar`.
 *
 * When a jar's Main-Class directly extends javafx.application.Application,
 * the java launcher refuses to start it outside a proper JavaFX module-path
 * setup — even though JavaFX is sitting right there on the classpath inside
 * this very jar — and fails with:
 *
 *   Error: JavaFX runtime components are missing, and are required to run this application
 *
 * Routing Main-Class through a plain class that just forwards to
 * Application.launch(...) (here, via MainApp.main) avoids that check
 * entirely. This class must NOT extend Application.
 */
public final class Launcher {
    public static void main(String[] args) {
        MainApp.main(args);
    }
}
