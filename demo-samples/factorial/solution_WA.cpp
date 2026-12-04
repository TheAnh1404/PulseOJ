#include <iostream>

int main() {
    int n;
    if (std::cin >> n) {
        long long ans = 1;
        // Intentional bug: stops at n - 1
        for (int i = 2; i < n; ++i) {
            ans *= i;
        }
        std::cout << ans << '\n';
    }
    return 0;
}
