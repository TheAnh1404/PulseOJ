import sys

tokens = sys.stdin.read().split()
if tokens:
    n = int(tokens[0])
    ans = 1
    # Intentional bug: stops at n - 1
    for i in range(2, n):
        ans *= i
    print(ans)
