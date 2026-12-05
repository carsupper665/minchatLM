package minechatlm.client;

public final class ItemQueryIronTest {
    public static void main(String[] args) {
        iron("鐵怎麼做");
        iron("鐵錠怎麼拿");
        iron("iron");
        iron("How do I smelt iron?");
        iron("铁锭怎么拿");
        for (String other : new String[] {"鐵砧怎麼做", "鐵粒怎麼做", "iron ore", "iron nugget", "鐵塊怎麼做"}) {
            if (ItemQuery.candidateId(other) != null) throw new AssertionError(other + " must not take the iron ingot shortcut");
        }
        if (ItemQuery.candidateId("鐵礦怎麼拿") != null || ItemQuery.isHowTo("今天挖到鐵")) {
            throw new AssertionError("Only exact iron aliases should get the iron ingot shortcut");
        }
        System.out.println("ItemQueryIronTest ok");
    }

    private static void iron(String question) {
        if (!ItemQuery.isHowTo(question)) throw new AssertionError("Expected how-to: " + question);
        String id = ItemQuery.candidateId(question);
        if (!"minecraft:iron_ingot".equals(id)) throw new AssertionError(question + " resolved to " + id);
    }
}
