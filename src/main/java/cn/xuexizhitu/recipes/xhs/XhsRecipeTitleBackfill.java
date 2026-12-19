package cn.xuexizhitu.recipes.xhs;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 历史 FULL 笔记标题回填：把「无标题 / 今天我们吃什么」等泛化标题按正文里的菜名改正，
 * 并把已缓存的 FULL 笔记按菜名挂回候选池，避免「已显示缓存却找不到做法」。
 * 只处理已缓存的笔记，不触发任何小红书回源。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class XhsRecipeTitleBackfill {
    private final XhsRecipeRepository repository;
    private final XhsRecipeService service;

    public record BackfillResult(int scanned, int renamed, int attached) {}

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        try {
            BackfillResult result = backfill();
            log.info("XHS title backfill done: scanned={} renamed={} attached={}",
                    result.scanned(), result.renamed(), result.attached());
        } catch (RuntimeException e) {
            log.warn("XHS title backfill skipped", e);
        }
    }

    public BackfillResult backfill() {
        List<XhsRecipeRepository.NoteTitleRow> rows = repository.listFullNoteTitles();
        int renamed = 0;
        int attached = 0;
        for (XhsRecipeRepository.NoteTitleRow row : rows) {
            String fixed = service.preferredTitle(row.title(), row.content(), true);
            if (fixed == null || fixed.isBlank()) continue;
            if (!fixed.equals(row.title())) {
                repository.updateNoteTitle(row.noteId(), fixed);
                renamed++;
            }
            String dish = repository.findCatalogNameContainedIn(fixed);
            if (dish == null || dish.isBlank()) continue;
            String keyword = XhsRecipeService.keywordOf(XhsRecipeService.normalizeDishName(dish));
            repository.prependToSearchReady(XhsRecipeService.queryKeyOf(keyword), keyword, row.noteId());
            attached++;
        }
        return new BackfillResult(rows.size(), renamed, attached);
    }
}
