package com.vectorsearch.web;

import com.vectorsearch.common.ApiResult;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 健康检测接口。
 *
 * <p>用途：容器编排探针、网关存活检查、发版后自检。</p>
 *
 * <ul>
 *   <li>{@code GET /api/health}：返回服务状态与运行时信息</li>
 * </ul>
 */
@RestController
@RequestMapping("/api")
public class HealthController {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 启动时间，用于计算运行时长 */
    private final Instant startTime = Instant.now();

    @Value("${spring.application.name:vector-search}")
    private String appName;

    @Value("${server.port:8080}")
    private String port;

    /**
     * 健康检测。
     *
     * <p>服务本身存活即返回 HTTP 200；若后续接入数据库/向量库，可在此处加入依赖项检查，
     * 依赖不可用时返回 503。</p>
     *
     * @return 服务状态信息
     */
    @GetMapping("/health")
    public ResponseEntity<ApiResult<Map<String, Object>>> health() {
        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "UP");
        data.put("app", appName);
        data.put("port", port);
        data.put("startTime", LocalDateTime.ofInstant(startTime, ZoneId.systemDefault()).format(TIME_FMT));
        data.put("uptimeSeconds", uptimeMs / 1000);
        data.put("javaVersion", System.getProperty("java.version"));
        data.put("timestamp", LocalDateTime.now().format(TIME_FMT));

        return ResponseEntity.ok(ApiResult.ok(data));
    }
}
