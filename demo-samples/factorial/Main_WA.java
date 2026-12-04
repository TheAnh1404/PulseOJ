import java.util.Scanner;

public class Main {
    public static void main(String[] args) {
        Scanner sc = new Scanner(System.in);
        if (sc.hasNextInt()) {
            int n = sc.nextInt();
            long ans = 1;
            // Intentional bug: stops at n - 1
            for (int i = 2; i < n; i++) {
                ans *= i;
            }
            System.out.println(ans);
        }
    }
}
