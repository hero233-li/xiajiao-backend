package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.common.BusinessException;
import cn.xuexizhitu.common.ErrorCode;
import cn.xuexizhitu.recipes.RecipeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「加入我的菜谱池」：把一条小红书笔记转换成当前用户的个人菜谱（只支持从笔记推断基础字段）。
 * 原始内容缺失的字段留空/默认并在结果里提示，不编造精确热量。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class XhsRecipeImportService {
    private static final Pattern CALORIES = Pattern.compile("(\\d{2,4})\\s*(?:大卡|千卡|kcal)");
    private static final Pattern MINUTES = Pattern.compile("(\\d{1,3})\\s*(?:分钟|min)");
    private static final Pattern CN_MINUTES = Pattern.compile("([零一二两三四五六七八九十半]{1,3})\\s*分钟");
    private static final Pattern HALF_HOUR = Pattern.compile("半\\s*(?:个)?小时");
    private static final Pattern HASHTAG = Pattern.compile("[#＃]([^#＃\\s\\[\\]]{1,30})");
    private static final Pattern NUMBERED_LINE = Pattern.compile("^\\s*(?:\\d{1,2}|[一二三四五六七八九十]{1,2})\\s*[.、)）]\\s*(.+)$");
    private static final Pattern LEADING_DECOR = Pattern.compile("^[\\p{So}\\p{Cn}\\p{Sk}\\s•·\\-*]+");

    private final XhsRecipeService xhsRecipeService;
    private final RecipeService recipeService;

    public record ImportResult(
            RecipeService.RecipeItemDto item,
            boolean duplicate,
            List<String> missingFields,
            String notice) {}

    record RecipeDraft(
            String name, String mealType, List<String> tags, int calories, int prepMinutes,
            String ingredients, String steps, List<String> missingFields) {}

    public ImportResult importNote(String rawNoteId) {
        if (rawNoteId == null || !XhsMediaStorage.validNoteId(rawNoteId.trim())) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "笔记编号不合法");
        }
        String noteId = rawNoteId.trim();
        XhsRecipeService.DetailDto detail = xhsRecipeService.getNoteDetail(noteId, null, false);
        RecipeDraft draft = draftFromDetail(detail);

        // 同名菜谱已存在则直接复用，避免反复点「加入」造成重复条目。
        for (RecipeService.RecipeItemDto existing : recipeService.listItems(null)) {
            if (existing.name() != null && existing.name().equalsIgnoreCase(draft.name())) {
                return new ImportResult(existing, true, List.of(), "已在你的菜谱池中");
            }
        }
        RecipeService.RecipeItemDto created = recipeService.createItem(new RecipeService.CreateRecipeRequest(
                draft.name(), draft.mealType(), draft.tags(), draft.calories(), draft.prepMinutes(),
                draft.ingredients(), draft.steps(), false));
        String notice = draft.missingFields().isEmpty()
                ? "已加入我的菜谱池"
                : "已加入我的菜谱池，部分字段由笔记推断，可自行补充";
        return new ImportResult(created, false, draft.missingFields(), notice);
    }

    static RecipeDraft draftFromDetail(XhsRecipeService.DetailDto detail) {
        String content = detail.content() == null ? "" : detail.content().replace("\r\n", "\n").replace('\r', '\n');
        String title = cleanTitle(detail.title(), content);
        String combined = title + "\n" + content;
        String mealType = inferMealType(combined);
        List<String> tags = inferTags(detail.tags(), content);
        int calories = inferCalories(combined);
        int prepMinutes = inferMinutes(combined);
        String ingredients = inferIngredients(content);
        String steps = inferSteps(content);
        List<String> missing = new ArrayList<>();
        if (ingredients.isBlank()) missing.add("ingredients");
        if (steps.isBlank()) missing.add("steps");
        if (calories <= 0) missing.add("calories");
        return new RecipeDraft(title, mealType, tags, calories, prepMinutes, ingredients, steps, List.copyOf(missing));
    }

    private static String cleanTitle(String raw, String content) {
        String title = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        if (title.isEmpty() || title.equals("(无标题)") || title.equals("无标题")) {
            for (String line : splitLines(content)) {
                String candidate = line.trim().replaceFirst("^[#＃]+", "").trim();
                if (!candidate.isEmpty()) {
                    title = candidate.length() > 30 ? candidate.substring(0, 30).trim() : candidate;
                    break;
                }
            }
        }
        if (title.isEmpty()) title = "小红书菜谱";
        if (title.length() > 120) title = title.substring(0, 120).trim();
        return title;
    }

    private static String inferMealType(String text) {
        String s = text.toLowerCase(Locale.ROOT);
        if (s.contains("早餐") || s.contains("早饭") || s.contains("早点") || s.contains("brunch")) return "BREAKFAST";
        if (s.contains("午餐") || s.contains("午饭") || s.contains("便当") || s.contains("带饭")) return "LUNCH";
        if (s.contains("晚餐") || s.contains("晚饭") || s.contains("夜宵") || s.contains("下饭")) return "DINNER";
        if (s.contains("加餐") || s.contains("甜品") || s.contains("下午茶") || s.contains("零食") || s.contains("蛋糕")) return "SNACK";
        return "LUNCH";
    }

    private static List<String> inferTags(List<String> rawTags, String content) {
        Set<String> seen = new LinkedHashSet<>();
        if (rawTags != null) {
            for (String t : rawTags) {
                String v = t == null ? "" : t.trim().replaceAll("^[#＃]+", "");
                if (!v.isEmpty() && v.length() <= 30) seen.add(v);
                if (seen.size() >= 8) break;
            }
        }
        if (seen.size() < 8) {
            Matcher m = HASHTAG.matcher(content);
            while (m.find() && seen.size() < 8) {
                String v = m.group(1).trim();
                if (!v.isEmpty() && v.length() <= 30) seen.add(v);
            }
        }
        return List.copyOf(seen);
    }

    private static int inferCalories(String text) {
        Matcher m = CALORIES.matcher(text);
        if (m.find()) {
            try {
                return Math.max(0, Math.min(5000, Integer.parseInt(m.group(1))));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static int inferMinutes(String text) {
        Matcher m = MINUTES.matcher(text);
        if (m.find()) {
            try {
                int v = Integer.parseInt(m.group(1));
                if (v > 0 && v <= 600) return v;
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        if (HALF_HOUR.matcher(text).find()) return 30;
        Matcher cn = CN_MINUTES.matcher(text);
        if (cn.find()) {
            int v = parseChineseNumber(cn.group(1));
            if (v > 0 && v <= 600) return v;
        }
        return 15;
    }

    private static int parseChineseNumber(String s) {
        if (s == null || s.isEmpty()) return 0;
        if (s.equals("半")) return 30;
        String digits = "零一二三四五六七八九";
        int ten = s.indexOf('十');
        try {
            if (ten >= 0) {
                int tens = ten == 0 ? 1 : digits.indexOf(s.charAt(0));
                int ones = ten == s.length() - 1 ? 0 : digits.indexOf(s.charAt(ten + 1));
                return Math.max(0, tens) * 10 + Math.max(0, ones);
            }
            int d = digits.indexOf(s.charAt(0));
            return Math.max(0, d);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String inferIngredients(String content) {
        List<String> lines = splitLines(content);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (!looksLikeIngredientHeading(line)) continue;
            String after = afterColon(line);
            if (!after.isBlank() && !isSectionHeading(after)) addIngredient(out, after);
            for (int j = i + 1; j < lines.size() && out.size() < 16; j++) {
                String next = lines.get(j).trim();
                if (next.isEmpty()) break;
                if (isSectionHeading(next) || NUMBERED_LINE.matcher(next).matches() || next.startsWith("#")) break;
                if (next.length() > 120) break;
                addIngredient(out, next);
            }
            if (!out.isEmpty()) break;
        }
        if (out.isEmpty()) {
            // 无「食材：」标题时，退而收集带数量单位且较短的原料行，避免完全缺失。
            for (String raw : lines) {
                String line = raw.trim();
                if (line.isEmpty() || line.length() > 60 || NUMBERED_LINE.matcher(line).matches()) continue;
                if (line.matches(".*(\\d+\\s*(?:克|g|个|颗|瓣|片|勺|ml|毫升)|适量|少许).*")) addIngredient(out, line);
                if (out.size() >= 12) break;
            }
        }
        return String.join("\n", out);
    }

    private static void addIngredient(List<String> out, String raw) {
        String v = cleanLine(raw);
        v = v.replaceAll("[，,、;；]+$", "").trim();
        if (v.isEmpty() || v.length() > 160) return;
        if (!out.contains(v)) out.add(v);
    }

    private static String inferSteps(String content) {
        List<String> lines = splitLines(content);
        List<String> out = new ArrayList<>();
        for (String raw : lines) {
            Matcher m = NUMBERED_LINE.matcher(raw.trim());
            if (m.find()) {
                String v = cleanLine(m.group(1));
                if (!v.isEmpty()) out.add(v);
                if (out.size() >= 20) break;
            }
        }
        if (out.isEmpty()) {
            for (int i = 0; i < lines.size() && out.size() < 20; i++) {
                String line = lines.get(i).trim();
                if (!looksLikeStepHeading(line)) continue;
                String after = afterColon(line);
                if (!after.isBlank()) addStep(out, after);
                for (int j = i + 1; j < lines.size() && out.size() < 20; j++) {
                    String next = lines.get(j).trim();
                    if (next.isEmpty()) continue;
                    if (next.startsWith("#") || next.length() > 500) break;
                    addStep(out, next);
                }
                break;
            }
        }
        if (out.isEmpty()) {
            String fallback = cleanLine(content.replaceAll("[#＃][^#＃\\n]{1,40}(?:\\[[^\\]]*\\][#＃])?", " "));
            if (!fallback.isEmpty()) out.add(fallback.length() > 1500 ? fallback.substring(0, 1500) : fallback);
        }
        return String.join("\n", out);
    }

    private static void addStep(List<String> out, String raw) {
        String v = cleanLine(raw);
        if (v.isEmpty()) return;
        if (v.length() > 500) v = v.substring(0, 500);
        if (!out.contains(v)) out.add(v);
    }

    private static boolean looksLikeIngredientHeading(String line) {
        return line.contains("食材") || line.contains("用料") || line.contains("配料")
                || line.startsWith("主料") || line.startsWith("材料");
    }

    private static boolean looksLikeStepHeading(String line) {
        return line.contains("做法") || line.contains("步骤") || line.contains("制作方法")
                || line.contains("烹饪步骤") || line.contains("教程");
    }

    private static boolean isSectionHeading(String line) {
        return looksLikeStepHeading(line) || looksLikeIngredientHeading(line);
    }

    private static String afterColon(String line) {
        int idx = -1;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '：' || c == ':') {
                idx = i;
                break;
            }
        }
        if (idx < 0) return "";
        return line.substring(idx + 1).trim();
    }

    private static List<String> splitLines(String content) {
        List<String> lines = new ArrayList<>();
        if (content == null) return lines;
        for (String s : content.split("\n")) {
            String cleaned = s.replace('\u3000', ' ').trim();
            lines.add(cleaned);
        }
        return lines;
    }

    private static String cleanLine(String raw) {
        if (raw == null) return "";
        String v = raw.trim();
        v = LEADING_DECOR.matcher(v).replaceFirst("");
        v = v.replaceAll("\\s+", " ").trim();
        v = v.replaceAll("\\s*#[^#\\s]{1,30}(?:\\[[^\\]]*\\][#＃]?)?", "").trim();
        return v;
    }
}
