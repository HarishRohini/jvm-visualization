/** Prints markers around two identical calls, so a class-loading log can be split between them. */
public class FirstLambda {
    public static void main(String[] args) {
        System.out.println("MARK start");
        Shop.withCoupon(3000, 500);
        System.out.println("MARK first");
        Shop.withCoupon(3000, 500);
        System.out.println("MARK second");
    }
}
