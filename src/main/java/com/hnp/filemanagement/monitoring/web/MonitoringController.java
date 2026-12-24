package com.hnp.filemanagement.monitoring.web;

import com.hnp.filemanagement.monitoring.MonitoringProperties;
import com.hnp.filemanagement.monitoring.SystemAlerts;
import com.hnp.filemanagement.monitoring.SystemMonitor;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** What the application watches about itself (roadmap 13.8): the last look, the alerts that stand, and those that are over. */
@Controller
public class MonitoringController {

    private static final int CLOSED_SHOWN = 50;

    private final SystemMonitor monitor;
    private final SystemAlerts alerts;
    private final MonitoringProperties properties;
    private final GlobalGeneralLogging globalGeneralLogging;

    public MonitoringController(SystemMonitor monitor, SystemAlerts alerts, MonitoringProperties properties,
                                GlobalGeneralLogging globalGeneralLogging) {
        this.monitor = monitor;
        this.alerts = alerts;
        this.properties = properties;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    //MONITORING_PAGE
    @PreAuthorize("hasAuthority('MONITORING_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/settings/monitoring")
    public String page(Model model) {
        var open = alerts.open();
        globalGeneralLogging.detail("monitoring page, " + open.size() + " alert(s) standing");
        model.addAttribute("enabled", properties.enabled());
        model.addAttribute("metricsReadable", !properties.metricsToken().isEmpty());
        model.addAttribute("look", monitor.last().orElse(null));
        model.addAttribute("open", open);
        model.addAttribute("closed", alerts.closed(CLOSED_SHOWN));
        return "settings/monitoring.html";
    }
}
