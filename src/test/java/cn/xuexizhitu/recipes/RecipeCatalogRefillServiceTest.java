package cn.xuexizhitu.recipes;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RecipeCatalogRefillServiceTest {
    @Test
    void reserveContainsOnlyCuratedRealDishes() {
        List<String> reserve = RecipeCatalogRefillService.dailyReserve();
        assertThat(reserve.size()).isGreaterThanOrEqualTo(100);
        assertThat(reserve).contains("毛血旺", "莲藕猪蹄汤", "花胶鸡汤", "意式肉酱面");
        assertThat(reserve).doesNotContain("水煮毛豆", "番茄炒蛋", "每日补充");
    }

    @Test
    void refillIfNeededSkipsWhenAlreadyClaimedToday() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);
        RecipeCatalogRefillService service = new RecipeCatalogRefillService(jdbc);
        assertThat(service.refillIfNeeded()).isZero();
    }
}
