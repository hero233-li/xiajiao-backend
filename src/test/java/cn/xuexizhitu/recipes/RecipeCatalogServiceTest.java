package cn.xuexizhitu.recipes;

import cn.xuexizhitu.identity.domain.Role;
import cn.xuexizhitu.security.CurrentUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RecipeCatalogServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final RecipeCatalogService service = new RecipeCatalogService(jdbc);

    private void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new CurrentUser("u1", "u1", Role.USER, 0), null, List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void listClampsLimitAndReportsHasMore() {
        login();
        RecipeCatalogService.CatalogItemDto item = new RecipeCatalogService.CatalogItemDto(
                "c1", "番茄炒蛋", "家常菜", 100, 2, "xhs", List.of("热门"), false, false, false, null);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.contains("recipe_catalog_view v JOIN")) return 7;
            if (sql.contains("recipe_catalog_favorite f JOIN")) return 3;
            if (sql.contains("WHERE 1=1")) return 120;
            return 909;
        });
        when(jdbc.queryForObject("SELECT COUNT(*) FROM recipe_catalog", Integer.class)).thenReturn(909);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<RecipeCatalogService.CatalogItemDto>>any(),
                any(Object[].class))).thenReturn(List.of(item));

        RecipeCatalogService.CatalogPageDto page = service.list("", "", null, false, false, 10, 999);
        assertThat(page.limit()).isEqualTo(60);
        assertThat(page.total()).isEqualTo(120);
        assertThat(page.totalAll()).isEqualTo(909);
        assertThat(page.viewedTotal()).isEqualTo(7);
        assertThat(page.favoriteTotal()).isEqualTo(3);
        assertThat(page.items()).hasSize(1);
        assertThat(page.hasMore()).isTrue();
    }

    @Test
    void recordViewByNameMatchesLongestContainedDishBeforeCreatingNewItem() {
        login();
        RecipeCatalogService.CatalogItemDto item = new RecipeCatalogService.CatalogItemDto(
                "c1", "番茄炒蛋", "家常菜", 100, 2, "xhs", List.of("热门"), false, false, false, null);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<RecipeCatalogService.CatalogItemDto>>any(),
                any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.contains("LIKE CONCAT")) return List.of(item);
            return List.of(item);
        });
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        RecipeCatalogService.CatalogItemDto viewed = service.recordViewByName("巨下饭的番茄炒蛋，一口一个");
        assertThat(viewed.id()).isEqualTo("c1");
        verify(jdbc, never()).update(contains("INSERT INTO recipe_catalog "), any(Object[].class));
        verify(jdbc, atLeastOnce()).update(contains("INSERT INTO recipe_catalog_view"), any(Object[].class));
    }

    @Test
    void allNamesReturnsCatalogNamesForLandingWordCloud() {
        login();
        when(jdbc.queryForList(anyString(), eq(String.class))).thenReturn(List.of("番茄炒蛋", "红烧肉"));
        assertThat(service.allNames()).containsExactly("番茄炒蛋", "红烧肉");
        verify(jdbc).queryForList("SELECT name FROM recipe_catalog ORDER BY heat DESC, name ASC", String.class);
    }
}
