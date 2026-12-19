package cn.xuexizhitu.recipes;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 菜谱大全每日补充：从本地维护的真实家常菜候选表里按顺序补录，不访问抓取桥、不调用小红书。
 * 表在 classpath:recipes/recipe-catalog-daily-reserve.txt，每行一个菜名；写入时全局唯一约束保证不重复。
 * 数据库里的“每日补充”日志保证每个自然日只执行一次，重启也会补跑当天。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecipeCatalogRefillService {
    private static final Pattern DISH_NAME = Pattern.compile("^[\\u4e00-\\u9fff]{2,10}$");
    private static final List<String> DAILY_RESERVE = loadReserve();

    private final JdbcTemplate jdbc;

    @Value("${app.recipes.catalog-refill-max:10}")
    private int maxPerDay;

    /** 每天 04:25（Asia/Shanghai）补充最多 N 个新菜名。 */
    @Scheduled(cron = "${app.recipes.catalog-refill-cron:0 25 4 * * *}", zone = "Asia/Shanghai")
    public void scheduledRefill() {
        try {
            int added = refillIfNeeded();
            log.info("recipe catalog daily refill finished: added={}", added);
        } catch (Exception e) {
            log.warn("recipe catalog daily refill failed: {}", e.getClass().getSimpleName());
        }
    }

    /** 服务启动时若当天还没补过，则立即补一次（日志表按天唯一，重启不重复写）。 */
    @EventListener(ApplicationReadyEvent.class)
    public void refillOnStartup() {
        try {
            int added = refillIfNeeded();
            if (added > 0) log.info("recipe catalog startup refill added={}", added);
        } catch (Exception e) {
            log.warn("recipe catalog startup refill failed: {}", e.getClass().getSimpleName());
        }
    }

    /** 同一自然日只执行一次；日志表里已有当天记录则直接跳过。 */
    public int refillIfNeeded() {
        String day = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
        int claimed = jdbc.update("INSERT IGNORE INTO recipe_catalog_refill_log (refill_date, added_count) VALUES (?, 0)", day);
        if (claimed == 0) return 0;
        try {
            int added = refill();
            jdbc.update("UPDATE recipe_catalog_refill_log SET added_count = ? WHERE refill_date = ?", added, day);
            return added;
        } catch (RuntimeException e) {
            // 本日补录失败时撤销占位，下次调度还能再试
            jdbc.update("DELETE FROM recipe_catalog_refill_log WHERE refill_date = ?", day);
            throw e;
        }
    }

    /** 从本地候选表里依次挑尚未收录的真实家常菜，最多写入 maxPerDay 条（上限 30）。 */
    public int refill() {
        int limit = Math.max(0, Math.min(30, maxPerDay));
        if (limit == 0) return 0;
        int added = 0;
        for (String name : DAILY_RESERVE) {
            if (added >= limit) break;
            Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM recipe_catalog WHERE name = ?", Integer.class, name);
            if (exists != null && exists > 0) continue;
            int rows = jdbc.update(
                    "INSERT IGNORE INTO recipe_catalog (id, name, category, heat, note_count, source, tags) "
                            + "VALUES (?, ?, '家常菜', 0, 0, 'classic', '经典,每日补充')",
                    UUID.randomUUID().toString(), name);
            if (rows > 0) added++;
        }
        return added;
    }

    /** 供测试/运维查看当前内置候选数量。 */
    public static List<String> dailyReserve() {
        return DAILY_RESERVE;
    }

    private static List<String> loadReserve() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new ClassPathResource("recipes/recipe-catalog-daily-reserve.txt").getInputStream(), StandardCharsets.UTF_8))) {
            return reader.lines().map(String::trim).filter(name -> DISH_NAME.matcher(name).matches()).distinct().toList();
        } catch (IOException e) {
            throw new IllegalStateException("missing recipe-catalog-daily-reserve.txt", e);
        }
    }
}
