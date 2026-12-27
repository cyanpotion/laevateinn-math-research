package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.MonthDay;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Offline letters. Delivered originals stay with the player profile, outside the paper collection. */
final class StudioPost {
    private StudioPost() {}

    // Affection alone never establishes a publication, a paper count or a scene the player has watched.
    private record Letter(int threshold, String text) {}

    private static final List<Letter> LETTERS = List.of(
            new Letter(0, """
                    那支往右滚的铅笔

                    你好。我是莱雯婷。
                    先说明一下，桌子有一点歪。圆铅笔放在我这头，过一会儿就会滚到你那头去。刚才我试了三次，第三次还换了支短的。
                    所以，要是你在桌边捡到铅笔，拿来用就好。
                    右手边有两张空纸。第一张随便写，猜想也好，算到一半的式子也好。第二张我想留着，等我们弄清楚究竟在问什么，再把问题好好抄一遍。
                    今天要是只用上第一张，也很好。
                    请把咖啡往里推一点。桌子真的有点歪。

                    Lævateinn"""),
            new Letter(3, """
                    请把糖包留在第九页

                    借你一本旧讲义。封面那棵树有一片叶子画到了书脊上，摊平了才看得见。
                    第九页有个折成三角的糖包。那是我的书签。咖啡店每次都给我两包糖，我每次都忘了说我喝苦的。后来我学会了折这个，刚好套在页角上。
                    那页的末尾我写过一句“显然”。你猜怎么着？隔了一个夏天，我自己就读不懂了。补的三行挤在外侧，字有点小。
                    你读到那里，若也想添一行，夹张纸进去吧。我把另一包糖放在信封里了。

                    Lævateinn"""),
            new Letter(10, """
                    左边一张，右边一张

                    我把两种证明各抄了一份，剪成小纸条，打算照着每一步在另一边找出它的搭档。
                    本来排得很整齐。偏偏左边剩了一张，右边一张也没有。我找了半天，连袖口都翻了一遍。
                    后来才发现，右边有一步把两件事一起做了。沿着那个小小的“和”字剪开，恰好配成两对。
                    我喜欢这样读证明。遇到看不明白的地方，可以先拿起来，转一转，再放回去。
                    最后一对先留给你。剪刀在杯子后面，小心纸边。

                    Lævateinn"""),
            new Letter(30, """
                    窗边多了一把椅子

                    昨天整理抽屉，找出一叠很薄的描图纸。我试着把它覆在一页草稿上，下面的铅笔字还看得清清楚楚。
                    有些地方，我一直想重写。可每回拿起橡皮，又觉得舍不得。原来只要多垫一层纸，就能把两次的想法都留下来。
                    我搬了把椅子到窗边。那儿透光好，两个人并排看，谁也不用倒着认字。
                    以后遇到我在同一页上停很久，你可以过来坐。也许我会讲讲这行字的来历。也许我们就听一会儿雨。

                    Lævateinn"""),
            new Letter(50, """
                    轮到我带一道题了

                    绿色本子里有一页，我总是翻得特别快。今天写这封信的时候，我把它摊开了。
                    纸上画着几棵小树。我想知道，给每片叶子编上号码，再把号码擦掉，有多少张原本看着不同的图会变得一模一样？
                    试到第四棵，我把同一张图左右翻了个面，居然又数了一遍。旁边那只小蜗牛是我画来提醒自己慢一点的。
                    你若有兴致，我们改天一起给这些树排排队。现在也可以先忙你的。我终于肯让这一页夹着书签了。

                    Lævateinn"""));

    private static final MonthDay BIRTHDAY = MonthDay.of(3, 14);

    private static final String CATEGORY = "studio";
    private static final String INBOX = "post.json";
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private record Envelope(String event, String delivered, String original) {
        // Preserve the delivered original when appending mail from another platform.
        String text() {
            return original.replace("\r\n", "\n");
        }

        String page() {
            String text = text();
            if (!event.startsWith("letter-")) return text;
            int end = text.indexOf('\n');
            return text.substring(0, end) + " · " + delivered + text.substring(end);
        }
    }

    private record Inbox(int schema, List<Envelope> mail) {}

    // Pure originals for a first visit. No implicit global profile or clock.
    static List<String> letters(LocalDate date, double affection) {
        return deliver(List.of(), date, affection).stream().map(Envelope::original).toList();
    }

    /** The notebook may replay a birthday card without collecting mail on the player's behalf. */
    static boolean birthdayAvailable(Path profile, LocalDate today) {
        if (BIRTHDAY.equals(MonthDay.from(today))) return true;
        try {
            return read(ProfileFiles.read(profile, CATEGORY, INBOX, MAX_BYTES)).stream()
                    .anyMatch(letter -> letter.event().startsWith("birthday-"));
        } catch (IOException unavailable) {
            // A damaged inbox must not block unrelated chapters or unlock an unverified insert.
            return false;
        }
    }

    static List<String> letters(Path profile, LocalDate date, double affection) throws IOException {
        var stored = read(ProfileFiles.read(profile, CATEGORY, INBOX, MAX_BYTES));
        // Reopening the same mailbox does not touch its contents or require a write lock.
        if (deliver(stored, date, affection).size() != stored.size()) {
            ProfileFiles.update(profile, CATEGORY, INBOX, current -> {
                var combined = deliver(read(current), date, affection);
                byte[] next = JSON.writeValueAsBytes(new Inbox(1, combined));
                if (next.length > MAX_BYTES) throw new IOException("信箱已满，请先备份。");
                return next;
            });
            stored = read(ProfileFiles.read(profile, CATEGORY, INBOX, MAX_BYTES));
        }
        return stored.stream().map(Envelope::page).toList();
    }

    private static List<Envelope> read(Optional<byte[]> saved) throws IOException {
        if (saved.isEmpty()) return List.of();
        try {
            var inbox = JSON.readValue(saved.get(), Inbox.class);
            if (inbox.schema() != 1 || inbox.mail().isEmpty()) throw new IOException();
            var keys = new HashSet<String>();
            int milestone = 0;
            for (var letter : inbox.mail()) {
                var day = LocalDate.parse(letter.delivered());
                String key = letter.event();
                // A restored mailbox may outlive a template revision or a drop in affection.
                // Only the ordered event IDs establish prior delivery, never today's score.
                if (key.startsWith("letter-")) {
                    if (milestone >= LETTERS.size() || !key.equals("letter-" + LETTERS.get(milestone).threshold())) {
                        throw new IOException();
                    }
                    milestone++;
                } else if (milestone == 0 || !key.equals("year-" + day.getYear())
                        && !key.equals("birthday-" + latestBirthday(day).getYear())) {
                    throw new IOException();
                }
                String text = letter.text();
                if (!keys.add(key)
                        || text.indexOf('\n') < 1 || !text.endsWith("\n\nLævateinn")
                        || letter.original().length() > 2048) throw new IOException();
            }
            return inbox.mail();
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("私人信箱无法核对，已保留原件。");
        }
    }

    private static List<Envelope> deliver(List<Envelope> previous, LocalDate date, double affection) {
        var mail = new ArrayList<>(previous);
        var keys = new HashSet<String>();
        LocalDate last = null;
        int birthdays = 0;
        for (var item : previous) {
            keys.add(item.event());
            var day = LocalDate.parse(item.delivered());
            if (last == null || last.isBefore(day)) last = day;
            if (item.event().startsWith("birthday-")) birthdays++;
        }
        double available = Double.isFinite(affection) ? Math.max(0, affection) : 0;
        for (var letter : LETTERS) {
            String key = "letter-" + letter.threshold();
            if (available >= letter.threshold() && !keys.contains(key)) {
                mail.add(new Envelope(key, date.toString(), letter.text()));
            }
        }
        // Do not invent an earlier shared year for a new player or replay years skipped by a clock change.
        int year = date.getYear();
        LocalDate birthday = latestBirthday(date);
        LocalDate january = date.withDayOfYear(1);
        if (due(last, date, january) && !keys.contains("year-" + year)) {
            mail.add(new Envelope("year-" + year, date.toString(), newYear(year)));
        }
        if (due(last, date, birthday) && !keys.contains("birthday-" + birthday.getYear())) {
            String key = "birthday-" + birthday.getYear();
            mail.add(new Envelope(key, date.toString(), birthday(birthday.getYear(), birthdays)));
        }
        return mail;
    }

    private static LocalDate latestBirthday(LocalDate date) {
        var birthday = BIRTHDAY.atYear(date.getYear());
        return birthday.isAfter(date) ? birthday.minusYears(1) : birthday;
    }

    private static boolean due(LocalDate last, LocalDate date, LocalDate event) {
        // A same-day checkpoint may contain only the first of several eligible letters.
        // Its date does not acknowledge the remaining events. Their IDs prevent repeats.
        return last == null ? date.equals(event) : !event.isBefore(last);
    }

    private static String newYear(int year) {
        return String.format(Locale.ROOT, """
                跨年的那一行 · %d 年 1 月 1 日

                新年好。
                昨晚我换了本新日历。旧日历背面有个画到一半的图，最后一条边刚好断在纸沿上。我在新日历上接了一小段，把两页纸挨起来，总算画完了。
                早上才发觉，这样一来，想看完整的图，就得把去年十二月和今年一月一起摊开。嗯，桌子好像又有点小了。
                我给你留了一张对折的纸。要是有什么问题想带到新的一年，就写在折痕旁边。另一半留着，哪天想到下一步了，展开就能接着写。
                也可以先拿它垫一垫桌脚。

                Lævateinn""", year);
    }

    private static String birthday(int year, int previous) {
        if (previous == 1) return String.format(Locale.ROOT, """
                糖霜上的两条路 · %d 年 3 月 14 日

                今天的草莓刚好有六颗。我带了两把勺子，本来分起来很快的。
                第一把在糖霜上从这颗连到那颗，绕了一圈。第二把从中间抄了条近路。我想看看还有哪条路没走，拿眼镜布擦了擦镜片。
                等我戴好眼镜，一条小路已经塌了。奶油顺着勺尖留下的沟，慢慢流进盘子里。看来这张图得趁早画到纸上。
                我照着它描了一张，夹在卡片里。你拿到那张有个半圆缺口的纸了吗？靠近盘子的那个角，实在太甜了。

                Lævateinn""", year);
        if (previous > 1) return String.format(Locale.ROOT, """
                草莓书签 · %d 年 3 月 14 日

                今天拆蛋糕盒的时候，缎带一松，掉出来一张印着草莓的小卡片。大小刚好，可以拿来夹书。
                我把日期写在背面，下面还剩三行。想写一句今天最想记住的话，刚写完「我」，红笔就没水了。只好先拿铅笔补一行，结果两种颜色搭在一起，倒很好看。
                我给你也裁了一张。你愿意的话，就在背面写一件舍不得忘记的小事，夹进自己最喜欢的那本书里。
                这次我的那一行写的是「我把最后一颗草莓留到了最后」。

                Lævateinn""", year);
        return String.format(Locale.ROOT, """
                蛋糕旁的小纸签 · %d 年 3 月 14 日

                今天是我的生日。桌上的盘子请留一只给我，最好是边上画着蓝色小圆点的那只。
                我原想趁奶油还没化，先把分蛋糕的办法写下来。纸上画了个很圆的圆，标好圆心，直尺刚放上去，就看见盒子里有五颗草莓。
                ……我需要再想想。
                你忙完手头那一行再来就好。要是今天抽不出空，我们也可以另挑个下午，慢慢讨论第五颗草莓的去向。
                顺便说一声，寿星有个相当简短的解法。只用一把小勺子。

                Lævateinn""", year);
    }
}
