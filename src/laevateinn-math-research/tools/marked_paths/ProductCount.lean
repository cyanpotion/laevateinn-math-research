import Sum

/- V3C23–24. Count the earlier double step and the marked unit step
   by choosing two positions, then filling the remaining letters.
   The identities below use Pascal's rule throughout. -/
namespace ProductCount
open D05

private theorem pascal (n k : Nat) :
    binom (n+1) (k+1) = binom n (k+1) + binom n k := by
  rw [binom]

private theorem binom_zero (n : Nat) : binom n 0 = 1 := by
  rw [binom]

theorem binom_one (n : Nat) : binom n 1 = n := by
  induction n with
  | zero => rfl
  | succ n ih =>
    rw [binom, ih, binom]

/-- Distinguish one of the chosen positions. -/
theorem pick_double (n k : Nat) :
    (k+1) * binom (n+1) (k+1) = (n+1) * binom n k := by
  induction n generalizing k with
  | zero => cases k <;> simp [binom]
  | succ n ih =>
    cases k with
    | zero => simp [binom_one, binom_zero]
    | succ k =>
      rw [binom, Nat.mul_add, ih, Nat.succ_mul (k+1) (binom (n+1) (k+1)), ih,
        ← Nat.add_assoc, ← Nat.mul_add, ← pascal, Nat.succ_mul (n+1)]

/-- Distinguish one of the unchosen positions. -/
theorem pick_single (s k : Nat) :
    (s+1) * binom (s+1+k) k = (s+1+k) * binom (s+k) k := by
  cases k with
  | zero => simp [binom]
  | succ k =>
    rw [show s+(k+1) = s+1+k by omega]
    have h := pick_double (s+1+k) k
    suffices (s+1) * binom (s+1+(k+1)) (k+1) + (k+1) * binom (s+1+k+1) (k+1) =
        (s+1+(k+1)) * binom (s+1+k) (k+1) + (k+1) * binom (s+1+k+1) (k+1) from
      Nat.add_right_cancel this
    rw [← Nat.add_assoc (s+1), ← Nat.add_mul, h, ← Nat.mul_add, ← pascal,
      ← Nat.add_assoc (s+1)]

/-- With both kinds of letter present, the earlier position is forced
    to be the double step. There is no ordering factor in the product. -/
theorem twice_product (s k : Nat) (hs : 0 < s) (hk : 0 < k) :
    2 * (binom (s+k) 2 * binom (s+k-2) (k-1)) = s * k * binom (s+k) k := by
  cases s with
  | zero => omega
  | succ s =>
    cases k with
    | zero => omega
    | succ k =>
      have two : 2 * binom (s+1+k+1) 2 = (s+1+k+1) * binom (s+1+k) 1 :=
        pick_double (s+1+k) 1
      rw [show s+1+(k+1)-2 = s+k by omega, Nat.add_sub_cancel, ← Nat.mul_assoc 2,
        ← Nat.add_assoc (s+1), two, binom_one, Nat.mul_assoc, ← pick_single s k,
        Nat.mul_assoc, pick_double (s+1+k) k, Nat.mul_left_comm]

def base (s k : Nat) : Nat :=
  if k = 0 then s else 2 * s * binom (s+k) k

/-- The product only applies to positive s and k. At a boundary the
    distinguished pair does not exist. -/
def additional : Nat → Nat → Nat
  | 0, _ => 0
  | _, 0 => 0
  | s+1, k+1 => binom (s+1+(k+1)) 2 * binom (s+k) k

theorem no_singles (k : Nat) : base 0 k = 0 ∧ additional 0 k = 0 := by
  simp [base, additional]

theorem no_doubles (s : Nat) : base s 0 = s ∧ additional s 0 = 0 := by
  cases s <;> simp [base, additional]

theorem twice_additional (s k : Nat) :
    2 * additional s k = s * k * binom (s+k) k := by
  cases s with
  | zero => simp [additional]
  | succ s =>
    cases k with
    | zero => simp [additional]
    | succ k =>
      have h := twice_product (s+1) (k+1) (by omega) (by omega)
      rw [show s+1+(k+1)-2 = s+k by omega, Nat.add_sub_cancel] at h
      exact h

theorem even (s k : Nat) : 2 ∣ s * k * binom (s+k) k :=
  ⟨additional s k, (twice_additional s k).symm⟩

theorem quotient (s k : Nat) :
    additional s k = s * k * binom (s+k) k / 2 := by
  rw [← twice_additional, Nat.mul_div_cancel_left _ (by decide)]

end ProductCount

#print axioms ProductCount.pick_double
#print axioms ProductCount.binom_one
#print axioms ProductCount.pick_single
#print axioms ProductCount.twice_product
#print axioms ProductCount.no_singles
#print axioms ProductCount.no_doubles
#print axioms ProductCount.twice_additional
#print axioms ProductCount.even
#print axioms ProductCount.quotient
