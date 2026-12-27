"""Independent check for marked alternating 1/2-step paths.

For k >= 1 double steps, erase the colours and fix j of the k before
the mark.  The remaining n-2*k-1 singletons occupy k+2 gaps around
the doubles and the mark, giving C(n-k,k+1) arrangements.  The two
alternating colourings have combined weight 2+j.  Summing over j
gives (k+1)(k+4)/2.  For k=0 there is one colouring and n marks.

With t=z^2/(1-z), the gap factor is z*t^k/(1-z)^2.  The series of
(k+1)(k+4)/2 = C(k+2,2) + (k+1) is (2-t)/(1-t)^3.  Deduct 1 from
the constant for the single colouring at k=0.  Therefore
A(z) = z*(2-2*z-z^2)/(1-z-z^2)^3 - z/(1-z)^2.
"""

from itertools import product
from math import comb


def enumerate_paths(n):
    marks = weight = 0
    for size in range((n + 1) // 2, n + 1):
        for lengths in product((1, 2), repeat=size):
            if sum(lengths) != n:
                continue
            for path in product(*("S" if step == 1 else "RB" for step in lengths)):
                doubles = [c for c in path if c != "S"]
                if any(a == b for a, b in zip(doubles, doubles[1:])):
                    continue
                for i, step in enumerate(path):
                    if step == "S":
                        marks += 1
                        weight += 1 + path[:i].count("R")
    return marks, weight


def finite_sum(n):
    return n + sum((k + 1) * (k + 4) // 2 * comb(n - k, k + 1)
                   for k in range(1, (n - 1) // 2 + 1))


def paper_formula(n):
    # Both candidate manuscripts express the result by the total number of doubles.
    numerator = sum((n - 2 * k) * (k + 4) * comb(n - k, k)
                    for k in range(1, n // 2 + 1))
    if numerator % 2:
        raise ArithmeticError("non-integral weight")
    return n + numerator // 2


def coefficient(n):
    # Expand (1-z-z^2)^(-3) in powers of z+z^2, independently of gap counts.
    def d(m):
        return sum(comb(a + 2, 2) * comb(a, m - a) for a in range(m + 1))

    return 2 * d(n - 1) - 2 * d(n - 2) - d(n - 3) - n


def path_totals(limit):
    # A path with no double yet may choose either colour. Thereafter the next
    # double is forced. Track both marked and unmarked paths without dividing
    # by any colouring multiplicity.
    states = [{} for _ in range(limit + 1)]
    states[0][None] = (1, 0, 0)
    for n, by_colour in enumerate(states):
        yield sum(total for _, _, total in by_colour.values())
        for colour, (count, reds, total) in by_colour.items():
            def add(length, next_colour, extra_reds, extra_weight):
                if n + length > limit:
                    return
                destination = states[n + length]
                c, r, w = destination.get(next_colour, (0, 0, 0))
                destination[next_colour] = c + count, r + reds + extra_reds, w + total + extra_weight

            # A new singleton may be the mark on each hitherto unmarked path.
            add(1, colour, 0, count + reds)
            if colour != "B":
                add(2, "B", count, 0)
            if colour != "R":
                add(2, "R", 0, 0)


if __name__ == "__main__":
    print(" n  marked  enum    sum    ogf  paper")
    for n in range(15):
        marks, weight = enumerate_paths(n)
        formula, series = finite_sum(n), coefficient(n)
        paper = paper_formula(n)
        print(f"{n:2} {marks:7} {weight:5} {formula:6} {series:6} {paper:6}")
        if not weight == formula == series == paper:
            raise ArithmeticError((n, weight, formula, series, paper))
    print("All 15 checks passed.")
    for n, weight in enumerate(path_totals(100)):
        if not weight == finite_sum(n) == coefficient(n) == paper_formula(n):
            raise ArithmeticError((n, weight))
    print("State counts, sums and generating function agree through n=100.")
