package cn.xuexizhitu.recipes;

import cn.xuexizhitu.common.BusinessException;
import cn.xuexizhitu.common.ErrorCode;
import cn.xuexizhitu.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

@Service
@RequiredArgsConstructor
public class RecipeService {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final List<String> MEAL_ORDER = List.of("BREAKFAST", "LUNCH", "DINNER", "SNACK");
    private static final Set<String> VALID_MEAL_TYPES = Set.of("BREAKFAST", "LUNCH", "DINNER", "SNACK");

    private final JdbcTemplate jdbc;
    private final RecipeCatalogService catalog;

    public record RecipeItemDto(
            String id,
            String name,
            String mealType,
            List<String> tags,
            int calories,
            int prepMinutes,
            String ingredients,
            String steps,
            boolean favorite) {}

    public record DailyMealSlotDto(
            String id,
            String mealType,
            String recipeId,
            String recipeName,
            List<String> tags,
            int calories,
            int prepMinutes,
            String ingredients,
            String steps,
            boolean eaten) {}

    public record DailyPlanDto(
            String date,
            int totalCalories,
            int eatenCount,
            int poolCount,
            List<DailyMealSlotDto> meals) {}

    public record DrawRequest(
            String date,
            String mealType,
            String tag,
            Boolean favoritesOnly,
            Boolean includeSnack) {}

    public record SetSlotRequest(String date, String mealType, String recipeId) {}

    public record SetEatenRequest(String date, String mealType, boolean eaten) {}

    public record CheckinRequest(
            String date,
            String mealType,
            String catalogId,
            String dishName,
            Boolean replace) {}

    public record CheckinResultDto(
            boolean conflict,
            boolean replaced,
            String date,
            String mealType,
            String existingName,
            String dishName,
            DailyPlanDto plan) {}

    public record CreateRecipeRequest(
            String name,
            String mealType,
            List<String> tags,
            Integer calories,
            Integer prepMinutes,
            String ingredients,
            String steps,
            Boolean favorite) {}

    private record SeedRecipe(
            String name,
            String mealType,
            String tags,
            int calories,
            int prepMinutes,
            String ingredients,
            String steps) {}

    private static final List<SeedRecipe> DEFAULT_SEEDS = List.of(
            // BREAKFAST
            new SeedRecipe("番茄鸡蛋全麦三明治", "BREAKFAST", "快手,高蛋白,减脂", 360, 10,
                    "全麦吐司2片、鸡蛋1个、番茄半个、生菜2片、黑胡椒少许",
                    "平底锅煎熟鸡蛋；吐司夹入生菜、番茄片与煎蛋，撒少许黑胡椒对半切开即可。"),
            new SeedRecipe("燕麦牛奶蓝莓碗", "BREAKFAST", "快手,减脂,暖胃", 320, 8,
                    "即食燕麦50g、纯牛奶250ml、蓝莓1把、奇亚籽5g、坚果少许",
                    "牛奶小火煮开后加入燕麦拌匀焖3分钟，盛碗后铺上蓝莓与坚果。"),
            new SeedRecipe("皮蛋瘦肉粥配水煮蛋", "BREAKFAST", "暖胃,家常,高蛋白", 390, 20,
                    "大米60g、猪瘦肉50g、皮蛋1个、鸡蛋1个、姜丝、葱花、盐少许",
                    "米粥煮至黏稠，下腌好的瘦肉丝与皮蛋丁再煮5分钟，撒葱花姜丝调味，配水煮蛋。"),
            new SeedRecipe("葱花鸡蛋手抓饼卷", "BREAKFAST", "快手,家常", 430, 8,
                    "全麦手抓饼1张、鸡蛋1个、生菜2片、葱花、少许甜面酱",
                    "手抓饼双面煎脆，打入鸡蛋撒葱花凝固后翻面，夹入生菜卷起即可。"),
            new SeedRecipe("虾仁滑蛋吐司", "BREAKFAST", "高蛋白,快手,减脂", 350, 12,
                    "鲜虾仁60g、鸡蛋2个、全麦吐司1片、牛奶20ml、黑胡椒海盐",
                    "鸡蛋加牛奶打散，虾仁煎变色后倒入蛋液小火推炒至嫩滑，铺在烤脆吐司上。"),
            new SeedRecipe("紫薯豆浆配煎鸡胸", "BREAKFAST", "减脂,高蛋白", 370, 15,
                    "蒸紫薯1个、无糖豆浆250ml、鸡胸肉80g、生抽黑胡椒",
                    "紫薯蒸熟；鸡胸肉切片用黑胡椒海盐腌5分钟，少油煎熟，搭配热豆浆。"),

            // LUNCH
            new SeedRecipe("番茄牛腩盖饭", "LUNCH", "家常,下饭,高蛋白", 640, 35,
                    "牛腩150g、番茄2个、米饭1碗、洋葱半个、姜片、番茄酱1勺",
                    "牛腩焯水后炒香姜片洋葱与番茄出汁，加水小火炖25分钟收浓浇在米饭上。"),
            new SeedRecipe("香煎鸡胸肉藜麦饭", "LUNCH", "减脂,高蛋白,快手", 510, 18,
                    "鸡胸肉150g、杂粮藜麦饭150g、西兰花100g、圣女果5颗、黑胡椒海盐",
                    "鸡胸肉两面煎至金黄切条；西兰花焯水，与藜麦饭、圣女果装盘淋油醋汁。"),
            new SeedRecipe("青椒肉丝炒饭", "LUNCH", "快手,家常,下饭", 610, 15,
                    "隔夜米饭1碗、猪瘦肉80g、青椒1个、鸡蛋1个、生抽、蒜末",
                    "肉丝滑炒变色盛出；炒散鸡蛋与米饭，加入青椒丝与肉丝，淋生抽大火翻匀。"),
            new SeedRecipe("照烧鸡腿饭", "LUNCH", "下饭,高蛋白,家常", 650, 22,
                    "去骨鸡腿1只、米饭1碗、西兰花几朵、生抽2勺、蜂蜜1勺、料酒1勺",
                    "鸡腿皮朝下煎出油至金黄，倒入照烧汁小火焖收浓，切片铺饭配焯水西兰花。"),
            new SeedRecipe("虾仁滑蛋盖浇饭", "LUNCH", "快手,高蛋白,暖胃", 560, 12,
                    "鲜虾仁120g、鸡蛋3个、米饭1碗、水淀粉1勺、葱花、盐",
                    "虾仁炒熟；蛋液加少许水淀粉倒入锅中，中小火顺时针推至嫩滑，盖在热饭上。"),
            new SeedRecipe("麻婆豆腐配杂粮饭", "LUNCH", "下饭,家常,快手", 530, 15,
                    "嫩豆腐1盒、肉末60g、豆瓣酱1勺、蒜末、花椒粉、杂粮饭1碗",
                    "豆腐切块焯盐水；炒香肉末与豆瓣酱，加水煮沸下豆腐炖3分钟，勾芡撒葱花。"),
            new SeedRecipe("黑椒牛肉意面", "LUNCH", "高蛋白,快手", 590, 18,
                    "意面85g、牛肉片120g、洋葱、彩椒、黑胡椒酱2勺",
                    "意面煮8分钟捞出；炒香洋葱彩椒与腌好牛肉片，下意面与黑胡椒酱翻炒均匀。"),

            // DINNER
            new SeedRecipe("清蒸鲈鱼配蒜蓉青菜", "DINNER", "减脂,高蛋白,暖胃", 420, 20,
                    "鲈鱼半条、上海青200g、姜丝葱丝、蒸鱼豉油2勺、蒜末",
                    "鲈鱼铺姜片大火蒸8分钟，倒掉腥水淋蒸鱼豉油泼热油；青菜蒜蓉快炒。"),
            new SeedRecipe("冬瓜丸子汤配玉米", "DINNER", "暖胃,减脂,家常", 390, 22,
                    "冬瓜200g、猪肉或鸡肉丸子120g、甜玉米半根、姜丝、香菜",
                    "水开下姜丝与丸子煮浮起，加入冬瓜片煮透明，盐和白胡椒调味，配蒸玉米。"),
            new SeedRecipe("蒜蓉西兰花炒虾仁", "DINNER", "减脂,高蛋白,快手", 380, 12,
                    "鲜虾仁130g、西兰花180g、蒜末、蚝油半勺、黑胡椒",
                    "西兰花焯水1分钟；爆香蒜末炒熟虾仁，下西兰花与少许蚝油快速翻炒出锅。"),
            new SeedRecipe("番茄菌菇肥牛锅", "DINNER", "暖胃,高蛋白,家常", 490, 18,
                    "肥牛卷120g、番茄2个、金针菇、嫩豆腐、生菜、少许生抽",
                    "番茄炒出浓汁加水煮开，依次下菌菇、豆腐、肥牛与生菜煮熟调味即可。"),
            new SeedRecipe("口水鸡胸拌荞麦面", "DINNER", "减脂,快手,高蛋白", 440, 15,
                    "荞麦面70g、鸡胸肉100g、黄瓜丝、蒜末、生抽、陈醋、小米辣",
                    "荞麦面煮熟过凉，鸡胸肉煮熟撕丝，码上黄瓜丝，浇上调好的酸辣料汁拌匀。"),
            new SeedRecipe("洋葱炒蛋配清炒生菜", "DINNER", "快手,家常,减脂", 360, 10,
                    "洋葱半个、鸡蛋2个、生菜200g、生抽、蒜末",
                    "鸡蛋炒散盛出，洋葱炒软回锅翻匀；生菜猛火蒜蓉快炒，清淡不腻。"),
            new SeedRecipe("海带豆腐味噌汤配杂粮饭", "DINNER", "暖胃,减脂,快手", 410, 15,
                    "嫩豆腐半盒、干海带少许、味噌1勺、杂粮饭半碗、葱花",
                    "海带泡发与豆腐煮沸，关小火化开味噌撒葱花，配半碗热杂粮饭。"),

            // SNACK
            new SeedRecipe("无糖希腊酸奶坚果杯", "SNACK", "快手,高蛋白,减脂", 180, 3,
                    "无糖酸奶150g、每日坚果15g、香蕉半根或蓝莓少许",
                    "酸奶盛杯，表面铺上切片水果与坚果即可享用。"),
            new SeedRecipe("苹果肉桂切片配黑咖啡", "SNACK", "快手,减脂", 110, 5,
                    "苹果1个、肉桂粉少许、美式黑咖啡1杯",
                    "苹果洗净切片撒少许肉桂粉，搭配无糖美式，下午提神解馋。"),
            new SeedRecipe("水煮毛豆一小碗", "SNACK", "高蛋白,减脂,家常", 160, 12,
                    "鲜毛豆120g、八角1颗、花椒少许、盐",
                    "毛豆剪去两头，加香料和盐煮10分钟捞出沥干。"),
            new SeedRecipe("烤红薯半个配热绿茶", "SNACK", "暖胃,家常", 170, 20,
                    "小蜜薯1个（约150g）、热绿茶1杯",
                    "空气炸锅200℃烤20分钟至软糯出蜜，配热绿茶解腻。")
    );

    @Transactional
    public DailyPlanDto getDailyPlan(String rawDate) {
        String userId = CurrentUser.idOrThrow();
        LocalDate date = parseDateOrToday(rawDate);
        int poolCount = ensureSeeded(userId);
        return buildDailyPlan(userId, date, poolCount);
    }

    @Transactional
    public DailyPlanDto drawDaily(DrawRequest req) {
        String userId = CurrentUser.idOrThrow();
        LocalDate date = parseDateOrToday(req == null ? null : req.date());
        int poolCount = ensureSeeded(userId);

        String requestedMeal = normalizeOptionalMealType(req == null ? null : req.mealType());
        String tagFilter = req == null || req.tag() == null ? "" : req.tag().trim();
        boolean favoritesOnly = req != null && Boolean.TRUE.equals(req.favoritesOnly());
        boolean includeSnack = req != null && Boolean.TRUE.equals(req.includeSnack());

        List<RecipeItemDto> pool = queryPool(userId);
        Map<String, DailyMealSlotDto> existingBySlot = new HashMap<>();
        for (DailyMealSlotDto slot : queryDailySlots(userId, date)) {
            existingBySlot.put(slot.mealType(), slot);
        }

        List<String> targetSlots;
        if (requestedMeal != null) {
            targetSlots = List.of(requestedMeal);
        } else if (includeSnack) {
            targetSlots = List.of("BREAKFAST", "LUNCH", "DINNER", "SNACK");
        } else {
            targetSlots = List.of("BREAKFAST", "LUNCH", "DINNER");
        }

        for (String slot : targetSlots) {
            DailyMealSlotDto current = existingBySlot.get(slot);
            String excludeRecipeId = current == null ? null : current.recipeId();
            RecipeItemDto picked = pickRecipe(pool, slot, tagFilter, favoritesOnly, excludeRecipeId);
            if (picked != null) {
                upsertSlot(userId, date, slot, picked, false);
            }
        }
        return buildDailyPlan(userId, date, poolCount);
    }

    @Transactional
    public DailyPlanDto setSlot(SetSlotRequest req) {
        if (req == null || req.recipeId() == null || req.recipeId().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "请选择一道菜谱");
        }
        String userId = CurrentUser.idOrThrow();
        LocalDate date = parseDateOrToday(req.date());
        String mealType = requireMealType(req.mealType());
        int poolCount = ensureSeeded(userId);

        List<RecipeItemDto> found = jdbc.query(
                "SELECT id, name, meal_type, tags, calories, prep_minutes, ingredients, steps, favorite "
                        + "FROM recipe_item WHERE id = ? AND user_id = ?",
                this::mapRecipeItem,
                req.recipeId().trim(),
                userId);
        if (found.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "菜谱不存在");
        }
        upsertSlot(userId, date, mealType, found.get(0), false);
        return buildDailyPlan(userId, date, poolCount);
    }

    @Transactional
    public DailyPlanDto setSlotEaten(SetEatenRequest req) {
        if (req == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "请求参数不能为空");
        }
        String userId = CurrentUser.idOrThrow();
        LocalDate date = parseDateOrToday(req.date());
        String mealType = requireMealType(req.mealType());
        int updated = jdbc.update(
                "UPDATE daily_meal_plan SET eaten = ?, updated_at = UTC_TIMESTAMP(6) "
                        + "WHERE user_id = ? AND plan_date = ? AND meal_type = ?",
                req.eaten(),
                userId,
                date,
                mealType);
        if (updated == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "该餐次尚未生成食谱");
        }
        int poolCount = countPool(userId);
        return buildDailyPlan(userId, date, poolCount);
    }

    /**
     * 把全菜谱/榜单里的一道菜加入某天某餐次。只写菜名与默认热量/用时（recipe_id 为 NULL），
     * 不改动用户的 recipe_item 个人菜谱。该餐次已有不同菜且未确认替换时返回 conflict，不覆盖。
     */
    @Transactional
    public CheckinResultDto checkin(CheckinRequest req) {
        if (req == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "请求参数不能为空");
        }
        String userId = CurrentUser.idOrThrow();
        LocalDate date = parseDateOrToday(req.date());
        String mealType = req.mealType() == null || req.mealType().isBlank()
                ? "LUNCH" : requireMealType(req.mealType());
        RecipeCatalogService.CatalogItemDto dish = catalog.resolveForCheckin(req.catalogId(), req.dishName());
        int poolCount = ensureSeeded(userId);
        DailyMealSlotDto existing = queryDailySlots(userId, date).stream()
                .filter(slot -> slot.mealType().equals(mealType))
                .findFirst().orElse(null);
        if (existing != null && !existing.recipeName().equals(dish.name())
                && !Boolean.TRUE.equals(req.replace())) {
            return new CheckinResultDto(true, false, date.toString(), mealType,
                    existing.recipeName(), dish.name(), buildDailyPlan(userId, date, poolCount));
        }
        String tags = String.join(",", dish.tags());
        jdbc.update(
                "INSERT INTO daily_meal_plan "
                        + "(id, user_id, plan_date, meal_type, recipe_id, recipe_name, tags, calories, prep_minutes, ingredients, steps, eaten) "
                        + "VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?, '', '', false) "
                        + "ON DUPLICATE KEY UPDATE "
                        + "recipe_id = NULL, recipe_name = VALUES(recipe_name), tags = VALUES(tags), "
                        + "calories = VALUES(calories), prep_minutes = VALUES(prep_minutes), "
                        + "ingredients = '', steps = '', eaten = false, updated_at = UTC_TIMESTAMP(6)",
                UUID.randomUUID().toString(),
                userId,
                date,
                mealType,
                dish.name(),
                tags,
                dish.category().equals("减脂餐") ? 320 : 450,
                dish.category().equals("汤羹") ? 25 : 20);
        catalog.recordView(userId, dish.id());
        boolean replaced = existing != null && !existing.recipeName().equals(dish.name());
        return new CheckinResultDto(false, replaced, date.toString(), mealType,
                existing == null ? null : existing.recipeName(), dish.name(),
                buildDailyPlan(userId, date, poolCount));
    }

    @Transactional
    public List<RecipeItemDto> listItems(String rawMealType) {
        String userId = CurrentUser.idOrThrow();
        ensureSeeded(userId);
        String mealType = normalizeOptionalMealType(rawMealType);
        if (mealType == null) {
            return queryPool(userId);
        }
        return jdbc.query(
                "SELECT id, name, meal_type, tags, calories, prep_minutes, ingredients, steps, favorite "
                        + "FROM recipe_item WHERE user_id = ? AND meal_type = ? "
                        + "ORDER BY favorite DESC, created_at DESC",
                this::mapRecipeItem,
                userId,
                mealType);
    }

    @Transactional
    public RecipeItemDto createItem(CreateRecipeRequest req) {
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "菜名不能为空");
        }
        String userId = CurrentUser.idOrThrow();
        ensureSeeded(userId);

        String name = req.name().trim();
        if (name.length() > 120) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "菜名长度不能超过 120 个字符");
        }
        String mealType = requireMealType(req.mealType());
        List<String> cleanTags = sanitizeTags(req.tags());
        int calories = req.calories() == null ? 0 : Math.max(0, Math.min(5000, req.calories()));
        int prepMinutes = req.prepMinutes() == null ? 15 : Math.max(0, Math.min(600, req.prepMinutes()));
        String ingredients = req.ingredients() == null ? "" : req.ingredients().trim();
        String steps = req.steps() == null ? "" : req.steps().trim();
        boolean favorite = Boolean.TRUE.equals(req.favorite());

        String id = UUID.randomUUID().toString();
        jdbc.update(
                "INSERT INTO recipe_item (id, user_id, name, meal_type, tags, calories, prep_minutes, ingredients, steps, favorite) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id,
                userId,
                name,
                mealType,
                String.join(",", cleanTags),
                calories,
                prepMinutes,
                ingredients,
                steps,
                favorite);
        return new RecipeItemDto(id, name, mealType, cleanTags, calories, prepMinutes, ingredients, steps, favorite);
    }

    @Transactional
    public RecipeItemDto toggleFavorite(String id, boolean favorite) {
        String userId = CurrentUser.idOrThrow();
        int updated = jdbc.update(
                "UPDATE recipe_item SET favorite = ?, updated_at = UTC_TIMESTAMP(6) WHERE id = ? AND user_id = ?",
                favorite,
                id,
                userId);
        if (updated == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "菜谱不存在");
        }
        return jdbc.queryForObject(
                "SELECT id, name, meal_type, tags, calories, prep_minutes, ingredients, steps, favorite "
                        + "FROM recipe_item WHERE id = ? AND user_id = ?",
                this::mapRecipeItem,
                id,
                userId);
    }

    @Transactional
    public void deleteItem(String id) {
        String userId = CurrentUser.idOrThrow();
        int deleted = jdbc.update("DELETE FROM recipe_item WHERE id = ? AND user_id = ?", id, userId);
        if (deleted == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "菜谱不存在");
        }
    }

    private int ensureSeeded(String userId) {
        int existing = countPool(userId);
        if (existing > 0) {
            return existing;
        }
        for (SeedRecipe seed : DEFAULT_SEEDS) {
            jdbc.update(
                    "INSERT INTO recipe_item (id, user_id, name, meal_type, tags, calories, prep_minutes, ingredients, steps, favorite) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, false)",
                    UUID.randomUUID().toString(),
                    userId,
                    seed.name(),
                    seed.mealType(),
                    seed.tags(),
                    seed.calories(),
                    seed.prepMinutes(),
                    seed.ingredients(),
                    seed.steps());
        }
        return DEFAULT_SEEDS.size();
    }

    private int countPool(String userId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM recipe_item WHERE user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }

    private List<RecipeItemDto> queryPool(String userId) {
        return jdbc.query(
                "SELECT id, name, meal_type, tags, calories, prep_minutes, ingredients, steps, favorite "
                        + "FROM recipe_item WHERE user_id = ? "
                        + "ORDER BY favorite DESC, created_at DESC",
                this::mapRecipeItem,
                userId);
    }

    private List<DailyMealSlotDto> queryDailySlots(String userId, LocalDate date) {
        List<DailyMealSlotDto> rows = jdbc.query(
                "SELECT id, meal_type, recipe_id, recipe_name, tags, calories, prep_minutes, ingredients, steps, eaten "
                        + "FROM daily_meal_plan WHERE user_id = ? AND plan_date = ?",
                (rs, i) -> new DailyMealSlotDto(
                        rs.getString("id"),
                        rs.getString("meal_type"),
                        rs.getString("recipe_id"),
                        rs.getString("recipe_name"),
                        parseTags(rs.getString("tags")),
                        rs.getInt("calories"),
                        rs.getInt("prep_minutes"),
                        rs.getString("ingredients"),
                        rs.getString("steps"),
                        rs.getBoolean("eaten")),
                userId,
                date);
        rows.sort(Comparator.comparingInt(slot -> {
            int idx = MEAL_ORDER.indexOf(slot.mealType());
            return idx < 0 ? 99 : idx;
        }));
        return rows;
    }

    private DailyPlanDto buildDailyPlan(String userId, LocalDate date, int poolCount) {
        List<DailyMealSlotDto> meals = queryDailySlots(userId, date);
        int totalCalories = meals.stream().mapToInt(DailyMealSlotDto::calories).sum();
        int eatenCount = (int) meals.stream().filter(DailyMealSlotDto::eaten).count();
        return new DailyPlanDto(date.toString(), totalCalories, eatenCount, poolCount, meals);
    }

    private void upsertSlot(String userId, LocalDate date, String mealType, RecipeItemDto recipe, boolean eaten) {
        jdbc.update(
                "INSERT INTO daily_meal_plan "
                        + "(id, user_id, plan_date, meal_type, recipe_id, recipe_name, tags, calories, prep_minutes, ingredients, steps, eaten) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE "
                        + "recipe_id = VALUES(recipe_id), "
                        + "recipe_name = VALUES(recipe_name), "
                        + "tags = VALUES(tags), "
                        + "calories = VALUES(calories), "
                        + "prep_minutes = VALUES(prep_minutes), "
                        + "ingredients = VALUES(ingredients), "
                        + "steps = VALUES(steps), "
                        + "eaten = VALUES(eaten), "
                        + "updated_at = UTC_TIMESTAMP(6)",
                UUID.randomUUID().toString(),
                userId,
                date,
                mealType,
                recipe.id(),
                recipe.name(),
                String.join(",", recipe.tags()),
                recipe.calories(),
                recipe.prepMinutes(),
                recipe.ingredients(),
                recipe.steps(),
                eaten);
    }

    RecipeItemDto pickRecipe(
            List<RecipeItemDto> pool,
            String mealType,
            String tagFilter,
            boolean favoritesOnly,
            String excludeRecipeId) {
        List<RecipeItemDto> sameMeal = pool.stream()
                .filter(item -> mealType.equals(item.mealType()))
                .toList();
        if (sameMeal.isEmpty()) {
            sameMeal = pool;
        }
        if (sameMeal.isEmpty()) {
            return null;
        }

        List<RecipeItemDto> filtered = sameMeal.stream()
                .filter(item -> !favoritesOnly || item.favorite())
                .filter(item -> tagFilter == null || tagFilter.isBlank() || item.tags().contains(tagFilter))
                .toList();
        List<RecipeItemDto> candidates = filtered.isEmpty() ? sameMeal : filtered;

        if (excludeRecipeId != null && candidates.size() > 1) {
            List<RecipeItemDto> withoutCurrent = candidates.stream()
                    .filter(item -> !excludeRecipeId.equals(item.id()))
                    .toList();
            if (!withoutCurrent.isEmpty()) {
                candidates = withoutCurrent;
            }
        }
        return candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
    }

    private RecipeItemDto mapRecipeItem(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new RecipeItemDto(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("meal_type"),
                parseTags(rs.getString("tags")),
                rs.getInt("calories"),
                rs.getInt("prep_minutes"),
                rs.getString("ingredients"),
                rs.getString("steps"),
                rs.getBoolean("favorite"));
    }

    private static LocalDate parseDateOrToday(String raw) {
        if (raw == null || raw.isBlank()) {
            return LocalDate.now(SHANGHAI);
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "日期格式应为 YYYY-MM-DD");
        }
    }

    private static String normalizeOptionalMealType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return requireMealType(raw);
    }

    private static String requireMealType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "餐次不能为空");
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_MEAL_TYPES.contains(upper)) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "不支持的餐次类型：" + raw);
        }
        return upper;
    }

    private static List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split("[,，]"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
    }

    private static List<String> sanitizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String tag : tags) {
            if (tag == null) continue;
            String trimmed = tag.trim().replace(",", " ").replace("，", " ");
            if (!trimmed.isEmpty() && !out.contains(trimmed) && out.size() < 6) {
                out.add(trimmed.length() > 20 ? trimmed.substring(0, 20) : trimmed);
            }
        }
        return out;
    }
}
