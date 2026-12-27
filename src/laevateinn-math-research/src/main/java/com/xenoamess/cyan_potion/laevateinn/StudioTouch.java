package com.xenoamess.cyan_potion.laevateinn;

/** Offline room reactions. The caller owns the current affection and a zero-based count per object. */
final class StudioTouch {
    // Each group follows the same five trust thresholds as the companion design.
    private static final String[][] FACE = {
            {
                    "哎，眼镜要歪啦。有事可以直接叫我。", "嗯？有问题的话，指给我看就好。",
                    "等一下。我把这行写完就听你说。", "叫我莱雯婷博士就好。你算到哪儿了？",
                    "在听。慢慢说，先从你最拿不准的地方开始。"
            }, {
                    "好啦，轮到你证明了。铅笔在这儿。", "啊，数到几了……你帮我从左边再数一遍？",
                    "我在听呢。你刚才是不是想说，有反例？", "咦，我又拿粉笔当铅笔了？还好你叫我。",
                    "等我把眼镜擦亮点。这个负号藏得可真好。"
            }, {
                    "偏偏在我数到最后一棵树的时候。故意的吧？", "嗯，换你来讲。这回我当最爱追问的学生。",
                    "我在想那颗落单的点。单独一个点也是一棵树呀。", "差一点就写了个「显然」。还好你叫住我。",
                    "我想听你那种解法。我这条路绕了好大一圈。"
            }, {
                    "嗯，在这儿。陪我听一会儿窗外的声音吧。", "有时候，说一句「我不知道」还挺难的。我先来。",
                    "这一行我想了很久。你能听我从头讲讲吗？", "我好像把自己绕进去了。我们走到窗边想想？",
                    "今天可以先不擦黑板吗？我想看看我们走了多远。"
            }, {
                    "我刚好有个问题想问你。来，椅子往这儿挪挪。", "嗯，听见啦。今天想先听好消息，还是先听个怪猜想？",
                    "要歇一会儿吗？我去倒咖啡，布丁交给你分。", "第一排的同学，有没有兴趣上来画一棵树？",
                    "等我把这个问号圈起来。好了，今天从哪儿聊起？"
            }
    };

    private static final String[][] CLIP = {
            {
                    "发夹歪了吗？谢谢，我自己来就好。", "是两只圆环。画在纸上会看得更清楚。",
                    "发夹还在。刚才有一绺头发挡住眼镜了。", "这两个圆的交点？请看黑板，我画大一点。",
                    "嗯，夹稳了。刚才说到哪个条件了？"
            }, {
                    "我把两个圆盘的交集涂成了薄荷绿。像片叶子吧？", "你也觉得它像一副小眼镜？我第一次见它也这么想。",
                    "左边高了一点？……现在呢？", "发夹上的圆没变小，是我把黑板上的圆画大了。",
                    "想把这个图案画下来？圆规在第二个抽屉。"
            }, {
                    "把这两个圆慢慢拉开……瞧，外切时就只碰着一点了。", "要是拿它当圆规，今天的圆就全是扁的啦。",
                    "我一想题就会扶发夹。真的这么明显吗？", "你画左边的圆，我画右边的。中间写什么好呢？",
                    "再添两只圈，咱们就有四只轮子啦。"
            }, {
                    "我喜欢这个图案。转个角度，还是认得出来。", "这两个圆不用画得一样大。你按自己的习惯来。",
                    "以前我总想把两边摆得一模一样。现在这样也挺好。", "画偏了也先别擦。也许这个位置更有意思。",
                    "这回我把圆心留给你标。至少这一点，我很放心。"
            }, {
                    "看咱们的两只圆。今天把哪道题写进交集？", "小圆环当印章怎么样？就盖在咱们的草稿纸角上。",
                    "发夹画在便签上，旁边再添棵树。你来添最后一笔吧。", "你看这两只圈，像不像一辆还没装好车架的自行车？",
                    "嗯，扶正了。下次讲集合，借我画一下你的那一圈吧。"
            }
    };

    private static final String[][] GREENBOOK = {
            {
                    "这本绿皮誊本可以看。原稿还没整理好。", "第一页抄的是题目。别急着翻，先猜猜答案？",
                    "那一页先别翻，我还在核对符号。", "封面画的两只圆？是我用杯底描的。",
                    "这本里有好多问号。等我弄清楚了再讲给你听。"
            }, {
                    "只许看这一题哦。答案还在下一页藏着呢。", "我把两片叶子连起来了。多这一笔，树里就多了个环。",
                    "圈起来的都是没想通的地方。对，这页圈得有点多。", "这页借你看。先答应我，别笑我画的树。",
                    "看右下角那个小星星。它的意思是，明天再算一遍。"
            }, {
                    "这行我没想明白，能陪我看一下吗？", "左页是代数，右页是画图。我最喜欢它们碰头的地方。",
                    "这两堆纸条还剩最后一对。要不要试着把它们配起来？", "替我挑个符号吧。这一页的字母眼看就要用完了。",
                    "这一页我没誊清。你看得懂我的小箭头吗？"
            }, {
                    "有一页，我想讲给你听。先从这个小小的问号说起吧。", "那行被划掉的字也留着吧。我想记得自己怎么想的。",
                    "我把走不通的路也画下来了。我们一起找找岔口？", "这页没写完。其实我挺想听听你会怎么往下写。",
                    "这一段我念得慢一点。听到不对的地方，随时叫停。"
            }, {
                    "这页空了一半。我给你留的。", "你画图，我写旁注。咱们看看这回谁先写到页边。",
                    "这一页就叫「两个笨办法」怎么样？我还挺喜欢它们的。", "咱们来换一换。今天我提猜想，你负责挑毛病。",
                    "新本子的第一页最难下笔。要不，一人先画一个点？"
            }
    };

    private static final String[][] BOOKMARK = {
            {
                    "请留在原页。那是我看到一半的引理。", "嗯，是糖包。我喝咖啡不加糖，正好拿来夹书。",
                    "那张是旧讲义的纸边，夹在这里很合适。", "纸签上的四叶树，A—O—B 和 C—O—D 只在 O 相遇，没有公共边。",
                    "小心纸角。对齐这一行就好，谢谢。"
            }, {
                    "一片银杏叶，压平了就能当书签。", "这张糖纸能盖住四叶树的中心，四片叶子刚好露在外面。",
                    "这张小纸条上写着「从头再来」。有点吓人吧？", "你要用哪张？长的夹书，短的正好指到那一行。",
                    "这张是从草稿纸上裁下来的。背面还有半个括号呢。"
            }, {
                    "挑一张吧。我可以在背面给你画一棵小树。", "夹住这两页。来回翻一下，两种证法就能对着看了。",
                    "我在纸签上描了两条最长路。红笔和蓝笔只在树心碰了一下。", "折角朝左是想问你的，朝右是想和你一起试的。",
                    "这张看起来很普通吧？迎着光看，叶脉像一棵小树。"
            }, {
                    "纸签还在。嗯，这下我知道该从哪儿接着读了。", "有些页我会夹两张书签。这样，合上书也很安心。",
                    "你看，纸条上还有擦过的铅笔印。我想留着。", "今天先夹在这里，好吗？难的那一行可以慢慢看。",
                    "有张书签很旧了。能帮我挑张纸，给它做个小套子吗？"
            }, {
                    "这张空白的归你。写一句下次翻开书时想看到的话吧。", "一人夹一页。等下交换，看看我们选的是不是同一道题。",
                    "我留了两张窄纸签。刚好一张指你的解法，一张指我的。", "要不要做张双面的？正面写问题，背面画咱们的小树。",
                    "给今天的小问号挑个颜色吧。我投银杏叶一票。"
            }
    };

    private StudioTouch() { }

    enum Expression { LISTENING, PUZZLED, LAUGHING }

    private static int stage(double affection) {
        if (!Double.isFinite(affection)) return 0;
        return affection >= 50 ? 4 : affection >= 30 ? 3 : affection >= 10 ? 2 : affection >= 3 ? 1 : 0;
    }

    static Expression reaction(String id, double affection, int count) {
        if (id == null) return Expression.LISTENING;
        int stage = stage(affection);
        return switch (id) {
            case "face" -> switch (stage) {
                case 0 -> Expression.PUZZLED;
                case 2, 4 -> Expression.LAUGHING;
                default -> Integer.remainderUnsigned(count, FACE[stage].length) == 1
                        ? Expression.PUZZLED : Expression.LISTENING;
            };
            case "clip" -> stage == 0 ? Expression.PUZZLED : Expression.LAUGHING;
            case "greenbook" -> Expression.LAUGHING;
            default -> Expression.LISTENING;
        };
    }

    static String line(String id, double affection, int count) {
        String[][] lines = switch (id) {
            case "face" -> FACE;
            case "clip" -> CLIP;
            case "greenbook" -> GREENBOOK;
            case "bookmark" -> BOOKMARK;
            case null, default -> null;
        };
        if (lines == null) return "";
        String[] choices = lines[stage(affection)];
        return choices[Integer.remainderUnsigned(count, choices.length)];
    }
}
