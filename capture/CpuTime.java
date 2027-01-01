import java.lang.management.ManagementFactory;

/** Runs Orders, then prints the CPU time the whole process used, collector threads included. */
public class CpuTime {
    public static void main(String[] args) throws Exception {
        Orders.main(args);
        var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        System.out.println("CPU " + os.getProcessCpuTime() / 1_000_000);
    }
}
