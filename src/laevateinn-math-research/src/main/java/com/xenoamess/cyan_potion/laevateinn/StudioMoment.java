package com.xenoamess.cyan_potion.laevateinn;

import java.time.LocalDate;
import java.time.MonthDay;
import java.util.List;

/** Short, replayable bookmark stories. Reading one never records an event or changes the desk. */
final class StudioMoment {
    private StudioMoment() {}

    private record Bookmark(String title, String scene, String first, String familiar,
                            String colleague, String trusted, String together) {
        String read(double affection) {
            String line = !Double.isFinite(affection) || affection < 3 ? first
                    : affection < 10 ? familiar : affection < 30 ? colleague : affection < 50 ? trusted : together;
            return title + "\n\n" + scene + "\n\n“" + line + "”";
        }
    }

    private static final MonthDay BIRTHDAY = MonthDay.of(3, 14);
    private static final Bookmark STRAWBERRY = new Bookmark("草莓那一角",
            "小纸签上画着一块三角形蛋糕。叉子已经画到了盘底，最尖的那一角还留着一颗草莓。",
            "当然要留到最后。",
            "画的时候也一样。红铅笔最后才拿出来。",
            "哪怕把这块蛋糕再平分，草莓该归哪一边还是得商量。",
            "我试过先吃草莓。后来整块蛋糕吃得特别快，像少了一件要惦记的事。",
            "下次画两颗吧。这样我们各自都能留一颗到最后。");
    private static final Bookmark BIRTHDAY_STRAWBERRY = new Bookmark(STRAWBERRY.title(),
            STRAWBERRY.scene() + "今天盘沿多了一行小字。3.14159……写到开头的 3 旁边，就拐进了盘子里。",
            "今天是我的生日。盘子画小了。",
            "原想把生日写在盘边，写完三月十四，手就自己往下写了。",
            "沿着盘边绕一圈，小数还没写完。再往里绕一圈也写不完。",
            "每年画生日蛋糕，我都在想这回能写到第几位。结果总是给草莓留的地方更多。",
            "下一位是 2。铅笔给你，接着往里绕吧。我来扶着纸。");

    private static final List<Bookmark> BOOKMARKS = List.of(
            new Bookmark("一勺糖",
                    "莱雯婷把空糖包夹在书里，露出印着「一勺」的那半边。旁边的咖啡照旧没放糖。",
                    "糖给布丁了。纸袋还有用。",
                    "这一章读起来有点苦。我给它配了一勺糖。",
                    "翻到这里就该歇一会儿了。布丁也该凉了。",
                    "小时候我以为书合久了，纸也会沾上甜味。试过的，没成功。",
                    "糖包背面够写两个字。歇会。这个提议，你看怎么样？"),
            new Bookmark("一棵倒着长的树",
                    "绿色笔记本里伸出一截纸条，末端画着三根细枝。莱雯婷把纸条抽出来，树根竟在最上面。",
                    "图是正的。根在上面，往下读。",
                    "书一合上，它就只剩三片小叶子了。",
                    "如果改选这片叶子当根，树就换了个模样。要不要翻过来看看？",
                    "第一次在窗边画这棵树时，我照着玻璃里的倒影，画了好一会儿才发现。",
                    "这一面留给我画有根树。背面留给你，根放在哪儿都行。"),
            new Bookmark("右边那半个括号",
                    "两条窄纸签各画了半个括号。莱雯婷把它们分别塞进一章的开头和结尾。书一合拢，括号就配上了。",
                    "这一对别拆散。",
                    "比方才好。刚才我把附录也括进去了。",
                    "如果再夹一对小的，中间就能单独收一条引理。",
                    "以前读到一半总怕忘了从哪里绕出来的。多夹一枚，就找得回去了。",
                    "左边我来夹。读到你觉得该停的地方，就把右边那枚放下吧。"),
            new Bookmark("雨的刻度",
                    "一张细长的方格纸靠在窗边。玻璃上的雨滴滑过一格，莱雯婷就用铅笔点一下。两滴雨撞到了一起。",
                    "这次得重新数了。",
                    "刚才还是两位选手，现在只剩一位了。",
                    "要是记它们走过的路，这个点就该画成岔口了。",
                    "原先我想画一把尺子。雨下完，倒收了一小幅地图。",
                    "我喜欢这个岔口。下次下雨，我们一人描一条路吧。"),
            new Bookmark("会逃走的句号",
                    "书签下端有个圆圆的小孔。莱雯婷把它对准页末的句号，再往右挪了半格。句号不见了。",
                    "在纸下面。",
                    "看。让一句话说不完，只用半格。",
                    "拿它圈住小数点也行。挪之前要记得放回原位。",
                    "这是打孔器咬歪的一张。我舍不得扔，后来还常常用到。",
                    "下次讲到一半想停一停，就把句号藏起来。我们改天再接着读。"),
            new Bookmark("第零页",
                    "莱雯婷从旧讲义的白边裁下一张书签，端端正正写了个零，夹在封面和第一页之间。",
                    "页码没写错。",
                    "总得有个地方放开头之前的事。",
                    "可以先把记号写在这里。读到第三页就不用再猜那个字母了。",
                    "我偶尔会把最初想问的那句话写在这里。读远了，就回来看看。",
                    "这里还空着。要是你有特别想问的事，我们可以从第零页开始。"),
            new Bookmark("不肯站直的铅笔",
                    "一支短铅笔沿着书脊滚下来，停在一张折成小山的纸签前。莱雯婷把山尖又按低了一点。",
                    "刚好够用。",
                    "它总爱往地上跑。现在有座山拦着了。",
                    "再折一道，橡皮也有自己的小山谷。",
                    "每回削短一点，我就把山折小一点。今天这座，大概是最后一座了。",
                    "我想给这支铅笔留个位置。等它短得握不住了，就让它住在这里。"),
            new Bookmark("两列小圆点",
                    "纸签上有两列小圆点。莱雯婷给左右两列的点一一牵上线，笔尖停在最后一对之间。",
                    "这两点也要连起来。",
                    "线可以交叉。小圆点又不会绊倒。",
                    "最后这条给你画，怎么样？弯一点也行。",
                    "有时候我数到一半就忘了数到哪儿。画线的好处是，漏掉的点一直在等。",
                    "我想再画一张。你来排点，我来想怎么连。"),
            new Bookmark("钟楼的影子",
                    "午后的光把钟楼尖顶投在书签上。莱雯婷描完一边，另一边已经悄悄挪开了。",
                    "它动得比看起来快。",
                    "两边都照着描，塔就长胖了。",
                    "把时间写在两条线旁边，这张书签也能当一小截日晷。",
                    "我有一叠这样的纸。摞起来对着光，塔尖能走过半张桌子。",
                    "下个晴天要不要一起试试？同时落笔，看看能不能留住一座端正的塔。"),
            STRAWBERRY);

    static String next(LocalDate date, int index, double affection) {
        boolean birthday = BIRTHDAY.equals(MonthDay.from(date));
        int cake = BOOKMARKS.indexOf(STRAWBERRY);
        long first = birthday ? cake : date.toEpochDay();
        // A birthday overrides the normal rotation. On either side avoid a duplicate both
        // after restarting (same index) and when turning a page across midnight (index + 1).
        if (date.getMonth() == BIRTHDAY.getMonth()) {
            int side = date.getDayOfMonth() - BIRTHDAY.getDayOfMonth();
            if (Math.abs(side) == 1 && (Math.floorMod(first, BOOKMARKS.size()) == cake
                    || Math.floorMod(first + side, BOOKMARKS.size()) == cake)) {
                first -= 2L * side;
            }
        }
        Bookmark page = BOOKMARKS.get(Math.floorMod(first + index, BOOKMARKS.size()));
        return (birthday && page == STRAWBERRY ? BIRTHDAY_STRAWBERRY : page).read(affection);
    }
}
