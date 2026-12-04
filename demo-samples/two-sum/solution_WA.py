import sys

tokens = sys.stdin.read().split()
if len(tokens) >= 2:
    a, b = int(tokens[0]), int(tokens[1])
    print(a - b)
