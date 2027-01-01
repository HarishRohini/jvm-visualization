import java.util.*;

/** Creates order lines the way a service would, and keeps them in one of four ways. */
public class Orders {
    static final int BATCH = 1_000;
    static final ArrayDeque<Object> kept = new ArrayDeque<>();
    static long sold;

    /** One request's worth of short-lived objects: 1,000 lines and the list that holds them. */
    static List<Shop.Line> request(int id) {
        List<Shop.Line> lines = new ArrayList<>(BATCH);
        for (int i = 0; i < BATCH; i++) lines.add(new Shop.Line(id + i, 250));
        for (Shop.Line l : lines) sold += l.qty();
        return lines;
    }

    public static void main(String[] args) throws InterruptedException {
        String keep = args[0];
        int requests = Integer.parseInt(args[1]), window = Integer.parseInt(args[2]);
        for (int id = 0; id < requests; id++) {
            if (id % 20 == 0) Thread.sleep(1); // real services wait between requests
            List<Shop.Line> lines = request(id);
            switch (keep) {
                case "nothing" -> { }
                case "recent" -> { // a cache: every 4th request stays until newer ones push it out
                    if (id % 4 == 0) kept.add(lines);
                    if (kept.size() > window) kept.remove();
                }
                case "everything" -> { if (id % 4 == 0) kept.add(lines); } // a leak
                case "reports" -> { // now and then, one big array
                    if (id % 200 == 0) kept.add(new byte[2_500_000]);
                    if (kept.size() > window) kept.remove();
                }
            }
        }
        System.out.println(sold);
    }
}
