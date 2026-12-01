package com.vku.pulseoj.frontend;

import com.formdev.flatlaf.FlatLightLaf;
import com.vku.pulseoj.backend.master.MasterBackendController;
import com.vku.pulseoj.common.util.NetworkUtils;
import com.vku.pulseoj.frontend.ui.master.MasterMainFrame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Insets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * [TV1 & TV4] Master Server & Teacher Console Application Entry Point.
 * Launches the Master Node with a clean, modern, bright FlatLightLaf theme.
 */
public class MasterAppLauncher {

    private static final Logger logger = LoggerFactory.getLogger(MasterAppLauncher.class);

    public static void main(String[] args) {
        // Rule 3: Automatically configure actual LAN IPv4 to avoid 127.0.0.1 loopback error
        NetworkUtils.configureRmiHostname();

        // 1. Setup FlatLightLaf on EDT, then initialize backend asynchronously off EDT
        SwingUtilities.invokeLater(() -> {
            setupTheme();

            CompletableFuture.supplyAsync(MasterBackendController::new)
                    .whenComplete((controller, error) -> SwingUtilities.invokeLater(() -> {
                        if (error != null) {
                            Throwable cause = (error instanceof CompletionException && error.getCause() != null)
                                    ? error.getCause()
                                    : error;
                            logger.error("Error initializing Master Backend Controller: {}", cause.getMessage(), cause);
                            JOptionPane.showMessageDialog(
                                    null,
                                    "Failed to initialize Master Backend: " + cause.getMessage(),
                                    "Master Initialization Error",
                                    JOptionPane.ERROR_MESSAGE
                            );
                            System.exit(1);
                            return;
                        }

                        try {
                            MasterMainFrame frame = new MasterMainFrame(controller);
                            frame.setVisible(true);
                            logger.info("PulseOJ Master Application UI started.");
                        } catch (Exception e) {
                            logger.error("Error launching Master Application: {}", e.getMessage(), e);
                            JOptionPane.showMessageDialog(
                                    null,
                                    "Failed to launch Master UI: " + e.getMessage(),
                                    "Master Launch Error",
                                    JOptionPane.ERROR_MESSAGE
                            );
                            System.exit(1);
                        }
                    }));
        });
    }

    private static void setupTheme() {
        try {
            FlatLightLaf.setup();

            // Set modern rounded corners & spacing
            UIManager.put("Button.arc", 8);
            UIManager.put("Component.arc", 8);
            UIManager.put("ProgressBar.arc", 8);
            UIManager.put("TextComponent.arc", 8);
            UIManager.put("ScrollBar.thumbArc", 8);
            UIManager.put("ScrollBar.thumbInsets", new Insets(2, 2, 2, 2));

            // Clean Table styling
            UIManager.put("Table.rowHeight", 30);
            UIManager.put("Table.intercellSpacing", new Dimension(0, 1));
            UIManager.put("Table.gridColor", new Color(238, 242, 246));
            UIManager.put("TableHeader.height", 34);
            UIManager.put("TableHeader.font", new Font("Segoe UI", Font.BOLD, 12));

            // Clean TabbedPane styling
            UIManager.put("TabbedPane.tabInsets", new Insets(8, 18, 8, 18));
            UIManager.put("TabbedPane.selectedBackground", Color.WHITE);
            UIManager.put("TabbedPane.showTabSeparators", true);
            UIManager.put("TabbedPane.underlineColor", new Color(37, 99, 235));
            UIManager.put("TabbedPane.selectedForeground", new Color(37, 99, 235));
        } catch (Exception e) {
            logger.warn("Failed to initialize FlatLightLaf: {}", e.getMessage());
        }
    }
}
