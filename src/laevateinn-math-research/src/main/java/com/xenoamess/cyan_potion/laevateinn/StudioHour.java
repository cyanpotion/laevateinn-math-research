package com.xenoamess.cyan_potion.laevateinn;

import java.time.LocalDateTime;

/** Local dialogue only. The caller supplies the player's clock and decides when a greeting is welcome. */
final class StudioHour {
    private StudioHour() {}

    static String localize(StudioLanguage language, String greeting) {
        int stop = greeting.indexOf('。') + 1;
        if (stop <= 0 || stop == greeting.length()) return language.caption(greeting);
        return language.texts().format("room.greeting", "time", language.caption(greeting.substring(0, stop)),
                "season", language.caption(greeting.substring(stop)));
    }

    static String greeting(LocalDateTime now, double affection) {
        return greeting(now, affection, new StudioRoomOptions());
    }

    static String greeting(LocalDateTime now, double affection, StudioRoomOptions options) {
        double trust = Double.isFinite(affection) ? affection : 0;
        if (now.getMonthValue() == 3 && now.getDayOfMonth() == 14) {
            if (trust < 3) return "今天是圆周率日。嗯……也是我的生日。";
            if (trust < 10) return "圆周率日，也是我的生日。要尝块草莓蛋糕吗？";
            return "今天我过生日。蛋糕好平分，五颗草莓呢？";
        }

        int hour = now.getHour();
        String hello;
        if (hour < 5 || hour >= 22) hello = "夜深了。";
        else if (hour < 11) hello = "早上好。";
        else if (hour < 13) hello = "午安。";
        else if (hour < 17) hello = "下午好。";
        else hello = "晚上好。";

        var season = options.seasonFor(now.toLocalDate());
        if (season == StudioRoomOptions.Season.OFF) return hello;
        if (trust < 3) return hello + switch (season) {
            case SPRING -> "银杏冒新芽了。";
            case SUMMER -> "窗边的薄荷又长高了。";
            case AUTUMN -> "窗台上落了片金叶子。";
            default -> "杯子还烫，小心。";
        };
        if (trust < 10) return hello + switch (season) {
            case SPRING -> "看，银杏叶像不像小扇子？";
            case SUMMER -> "冰咖啡在左边，糖包在书里。";
            case AUTUMN -> "那片枫叶借我夹一页书吧。";
            default -> "窗边有点凉，坐台灯这边吧。";
        };
        if (trust < 30) return hello + switch (season) {
            case SPRING -> "帮我数数，枝头有几把小扇子？";
            case SUMMER -> "想听冰块碰杯子的声音吗？";
            case AUTUMN -> "我照着叶脉画了棵树，想看吗？";
            default -> "给你倒了热茶。先暖暖手吧。";
        };
        if (trust < 50) return hello + switch (season) {
            case SPRING -> "我把春天夹进书里了。看，这片花瓣。";
            case SUMMER -> "蝉声一停，我才听见自己的笔尖响。";
            case AUTUMN -> "这枚银杏书签，给你夹喜欢的那一页。";
            default -> "冬天的钟楼，从这两根树枝间看最清楚。";
        };
        return hello + switch (season) {
            case SPRING -> "一起给这片新叶画张小小的树图吧。";
            case SUMMER -> "窗边最凉快。我把两把椅子都挪过去了。";
            case AUTUMN -> "两片金叶子。咱们一人一枚书签。";
            default -> "两杯热茶，一块黑板。今天想画什么？";
        };
    }
}
