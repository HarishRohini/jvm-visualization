import java.util.function.IntUnaryOperator;

/** The small pricing program that every chapter follows. Prices are in cents. */
public class Shop {

    record Line(int qty, int price) {
        int gross() {
            return qty * price;
        }
    }

    interface Discount {
        int apply(int gross);
    }

    record TenPercent() implements Discount {
        public int apply(int gross) {
            return gross - gross / 10;
        }
    }

    record NoDiscount() implements Discount {
        public int apply(int gross) {
            return gross;
        }
    }

    static int total(int qty, int price) {
        int gross = qty * price;
        if (qty >= 10)
            gross -= gross / 10;
        return gross;
    }

    static Line line(int qty, int price) {
        return new Line(qty, price);
    }

    static int checkout(Line line, Discount discount) {
        int gross = line.gross();
        int net = discount.apply(gross);
        return addShipping(net);
    }

    static int addShipping(int net) {
        return net + 499;
    }

    static int withCoupon(int gross, int coupon) {
        IntUnaryOperator cut = g -> g - coupon;
        return cut.applyAsInt(gross);
    }

    static int units(int[] qtys) {
        int sum = 0;
        for (int i = 0; i < qtys.length; i++)
            sum += qtys[i];
        return sum;
    }

    /** Runs each example once, in the order that capture/Capture.java lists them. */
    public static void main(String[] args) {
        total(12, 250);
        total(3, 250);
        line(12, 250);
        checkout(new Line(12, 250), new TenPercent());
        checkout(new Line(12, 250), new NoDiscount());
        withCoupon(3000, 500);
        withCoupon(3000, 500);
    }
}
