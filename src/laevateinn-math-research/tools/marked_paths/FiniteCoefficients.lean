import Agreement

/-!
Finite coefficients of the uncolored word series. For degree n and word length j,
choose n positions out of 2j and then j of those n. Choosing the j positions
first instead gives the factor C(2j,j) and leaves C(j,n-j) possibilities.
This quotient has no subtraction in its indices, including when j > n.
-/
namespace FiniteCoefficients

open D05 B01

private theorem above (n k : Nat) (h : n < k) : binom n k = 0 := by
  induction n generalizing k with
  | zero => cases k with
    | zero => omega
    | succ k => rfl
  | succ n ih => cases k with
    | zero => omega
    | succ k => rw [binom, ih (k+1) (by omega), ih k (by omega)]

private theorem diag (j : Nat) : binom j j = 1 := by
  induction j with
  | zero => rfl
  | succ j ih => rw [binom, above j (j+1) (by omega), ih]

private theorem step (n k : Nat) :
    binom (n+1) (k+1) = binom n (k+1) + binom n k := by rw [binom]

/-- Count nested subsets in either order, allowing impossible sizes. -/
theorem nested (n j k : Nat) :
    binom n (j+k) * binom (j+k) j = binom n j * binom (n-j) k := by
  induction n generalizing j k with
  | zero =>
    cases j with
    | zero => simp [binom]
    | succ j => rw [above 0 (j+1+k) (by omega), above 0 (j+1) (by omega), Nat.zero_mul, Nat.zero_mul]
  | succ n ih =>
    cases j with
    | zero => simp [binom]
    | succ j =>
      cases k with
      | zero => rw [Nat.add_zero, diag, show binom (n+1-(j+1)) 0 = 1 by rw [binom]]
      | succ k =>
        by_cases h : j+1 ≤ n
        · -- The last element lies outside the larger set, in the smaller set, or in their difference.
          have smaller := ih j (k+1)
          rw [show j+(k+1) = j+1+k by omega] at smaller
          have split : binom (n-j) (k+1) = binom (n-(j+1)) (k+1) + binom (n-(j+1)) k := by
            rw [show n-j = n-(j+1)+1 by omega, binom]
          have outside := ih (j+1) (k+1)
          rw [← Nat.add_assoc (j+1) k 1] at outside ⊢
          rw [step n (j+1+k), Nat.add_mul, outside, step (j+1+k) j, Nat.mul_add,
              smaller, ih (j+1) k, step n j, Nat.succ_sub_succ_eq_sub, Nat.add_mul,
              ← Nat.add_assoc, ← Nat.mul_add, ← split]
        · rw [above (n+1) (j+1+(k+1)) (by omega), Nat.zero_mul, Nat.succ_sub_succ_eq_sub,
              show n-j = 0 by omega, show binom 0 (k+1) = 0 by rfl, Nat.mul_zero]

/-- The explicit Pascal recursor used in finite sums. -/
def pascal (n j : Nat) : Nat :=
  (Nat.rec (fun x : Nat => Nat.casesOn x 1 (fun _ => 0))
    (fun _ f x => Nat.casesOn x 1 (fun y => f y + f (Nat.succ y))) n j : Nat)

theorem pascal_eq (n j : Nat) : pascal n j = binom n j := by
  induction n generalizing j with
  | zero => cases j <;> rfl
  | succ n ih =>
    cases j with
    | zero => rfl
    | succ j =>
      change pascal n j + pascal n (j+1) = binom (n+1) (j+1)
      rw [step, ih, ih, Nat.add_comm]

def numerator (n j : Nat) := pascal (j+j) n * pascal n j
def coeff (n j : Nat) := numerator n j / pascal (j+j) j

/-- [x^n](x+x²)^j, with an exact natural-number division even for the empty word. -/
theorem coefficient (n j : Nat) :
    numerator n j = pascal (j+j) j * coeff n j ∧
    Int.ofNat (coeff n j) = power letter j n := by
  simp only [coeff, numerator, pascal_eq]
  by_cases h : j ≤ n
  · have ht := nested (j+j) j (n-j)
    rw [Nat.add_sub_of_le h, Nat.add_sub_cancel] at ht
    have hp := Agreement.power_binom j (n-j)
    rw [Nat.add_sub_of_le h] at hp
    rw [ht, Nat.mul_div_cancel_left _ (binom_pos j j), hp]
    exact ⟨rfl, rfl⟩
  · rw [power_vanishes n j (by omega), above n j (by omega), Nat.mul_zero, Nat.zero_div, Nat.mul_zero]
    exact ⟨rfl, rfl⟩

/-- Each summand counts exactly the words with j steps and total span n. -/
theorem by_length (n j : Nat) :
    coeff n j = ((Paths.words n).filter (fun w => w.length == j)).length := by
  have h := (coefficient n j).2
  rw [Agreement.power, (Agreement.letters_perm n j).length_eq] at h
  exact Int.ofNat_inj.mp h

def total (n N : Nat) := ((List.range (N+1)).map (fun j => coeff n j)).sum

/-- All cutoffs N ≥ n count each word of span n exactly once. -/
theorem stable_count (n N : Nat) (h : n ≤ N) : total n N = (Paths.words n).length := by
  apply Int.ofNat_inj.mp
  change Int.ofNat (total n N) = Int.ofNat (Paths.words n).length
  rw [← (Agreement.series n N h).1, partialSum, B01.sum, total]
  generalize List.range (N+1) = l
  induction l with
  | nil => rfl
  | cons j l ih =>
    have add (a b : Nat) : Int.ofNat (a+b) = Int.ofNat a + Int.ofNat b := rfl
    rw [List.map_cons, List.map_cons, List.sum_cons, List.sum_cons, add, ih, (coefficient n j).2]

def series : Series := fun n => Int.ofNat (total n n)

/-- The finite sums represent the full geometric series and invert 1-x-x². -/
theorem geometric_inverse : series = geometric ∧ conv denom series = one := by
  have eq : series = geometric := by
    funext n
    rw [series, stable_count n n (Nat.le_refl n), (Agreement.series n n (Nat.le_refl n)).2.1]
  exact ⟨eq, by rw [eq, B01.geometric_inverse]⟩

/-- Combining two numerators keeps a single division per summand. -/
theorem folded (n k : Nat) (h : k = n+1) :
    total (k+1) (k+1) = ((List.range (k+1)).map (fun j =>
      (numerator k j + numerator n j) / pascal (j+j) j)).sum := by
  have combine (j : Nat) :
      (numerator k j + numerator n j) / pascal (j+j) j = coeff k j + coeff n j := by
    rw [(coefficient k j).1, (coefficient n j).1, ← Nat.mul_add, pascal_eq,
        Nat.mul_div_cancel_left _ (binom_pos j j)]
  have split (l : List Nat) :
      (l.map (fun j => coeff k j + coeff n j)).sum =
        (l.map (fun j => coeff k j)).sum + (l.map (fun j => coeff n j)).sum := by
    induction l with
    | nil => rfl
    | cons j l ih =>
      simp only [List.map_cons, List.sum_cons, ih, Nat.add_add_add_comm (coeff k j) (coeff n j)]
  simp only [combine, split]
  change total (k+1) (k+1) = total k k + total n k
  rw [stable_count _ _ (Nat.le_refl _), stable_count k k (Nat.le_refl _), stable_count n k (by omega),
      Paths.length_words, Paths.length_words, Paths.length_words, h, Paths.fib]

end FiniteCoefficients

#print axioms FiniteCoefficients.nested
#print axioms FiniteCoefficients.pascal_eq
#print axioms FiniteCoefficients.coefficient
#print axioms FiniteCoefficients.by_length
#print axioms FiniteCoefficients.stable_count
#print axioms FiniteCoefficients.geometric_inverse
#print axioms FiniteCoefficients.folded
