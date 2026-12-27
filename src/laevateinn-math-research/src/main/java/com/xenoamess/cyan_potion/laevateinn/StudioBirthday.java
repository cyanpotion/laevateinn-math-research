package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.story.StoryBook;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook.Choice;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook.Page;

import java.util.List;

/** The first birthday insert can be reread without delivering another card. */
final class StudioBirthday {
    private StudioBirthday() { }

    static final StoryBook.Chapter PAGE = new StoryBook.Chapter("birthday", "最后一颗草莓", 0, List.of(
            new Page("你", "咖啡还冒着热气。我把小小的草莓蛋糕放在桌上，递给她一把塑料刀。", List.of()),
            new Page("你", "我在蛋糕正中用巧克力写了个 π。她挪开草稿纸，拿着刀比了好久。", List.of()),
            new Page("莱雯婷", "圆心在这里。沿着这条线切，面积刚好一样。", List.of()),
            new Page("你", "「可是草莓有五颗。」", List.of()),
            new Page("你", "她把刀放下了。", List.of()),
            new Page("莱雯婷", "……这个条件，你刚才怎么不说？", List.of(
                    new Choice("第五颗留给寿星", "那我把它拨到我的盘子里……唔，好甜。头一回先吃草莓呢。你看。现在就可以平分了。"),
                    new Choice("一人一半", "好，我来切，你先挑。哎，快拿勺子接一下，你那半颗要滑下去了！"),
                    new Choice("让她来分", "一人两颗。第五颗嘛……借我一把小勺子。我想把它压成草莓酱，在咱们两块蛋糕上各画一颗。"))),
            new Page("你", "一刀下去，巧克力写的 π 分到了两只盘子里。我把盘子往她那边推了推。「生日快乐，莱雯婷。」", List.of()),
            new Page("莱雯婷", "谢谢。你的盘子再靠过来一点点……好啦，π 又站稳了。", List.of())));
}
