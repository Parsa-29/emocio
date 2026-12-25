"""Check only the three known shipping.py variants in this exercise."""

import sys

CASES = ((0, 500), (9950, 500), (9999, 500), (10000, 0), (10001, 0), (50000, 0))
ORIGINAL = b"def shipping_fee(total):\n    return 0 if total > 10000 else 500\n"
VARIANTS = (
    ORIGINAL,
    ORIGINAL.replace(b">", b">="),
    b"def shipping_fee(total):\n    return 0\n",
)


def main():
    if len(sys.argv) != 2:
        print("REJECT expected one path to shipping.py", file=sys.stderr)
        return 2
    try:
        with open(sys.argv[1], "rb") as source:
            candidate = source.read(max(map(len, VARIANTS)) + 1)
    except OSError:
        print("REJECT cannot read shipping.py", file=sys.stderr)
        return 2

    # Execute only a trusted constant after byte-for-byte comparison.
    known = next((code for code in VARIANTS if code == candidate), None)
    if known is None:
        print("REJECT unknown shipping.py variant", file=sys.stderr)
        return 2

    namespace = {"__builtins__": {}}
    exec(known, namespace)
    shipping_fee = namespace["shipping_fee"]
    for total, expected in CASES:
        actual = shipping_fee(total)
        if actual != expected:
            print(f"FAIL {total} expected={expected} got={actual}")
            return 1
    print(f"PASS {len(CASES)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
