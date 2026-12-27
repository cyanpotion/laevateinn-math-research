import ReversalSum

/- V3C37–40. A formal series is its table of integer coefficients.
   Multiplication by 1-y-z is f ↦ f-Yf-Zf. Its inverse will be
   characterized by a unique recurrence in increasing total degree. -/
namespace Bivariate

abbrev Series := Nat → Nat → Int

def one : Series
  | 0, 0 => 1
  | _, _ => 0

def Y (f : Series) : Series
  | 0, _ => 0
  | s+1, k => f s k

def Z (f : Series) : Series
  | _, 0 => 0
  | s, k+1 => f s k

def H : Series := fun s k => Int.ofNat (D05.binom (s+k) k)
def W : Series := fun s k => Int.ofNat (Coeff.fixed s k)

private theorem above (n k : Nat) (h : n < k) : D05.binom n k = 0 := by
  induction n generalizing k with
  | zero => cases k with
    | zero => omega
    | succ => rfl
  | succ n ih =>
    cases k with
    | zero => omega
    | succ k => rw [D05.binom, ih _ (by omega), ih _ (by omega)]

private theorem diagonal (k : Nat) : D05.binom k k = 1 := by
  induction k with
  | zero => rfl
  | succ k ih => rw [D05.binom, above k (k+1) (by omega), ih]

theorem H_rec (s k : Nat) : H s k = one s k + Y H s k + Z H s k := by
  cases s <;> cases k
  · rfl
  · simp [H, one, Y, Z, diagonal]
  · simp [H, one, Y, Z, D05.binom]
  · rename_i s k
    simp only [H, one, Y, Z, Int.zero_add]
    rw [show s+1+(k+1) = s+(k+1)+1 by omega, D05.binom,
      show s+1+k = s+(k+1) by omega]
    rfl

/-- Coefficients of a/(1-y-z), calculated only from lower degrees. -/
def resolve (a : Series) : Series
  | 0, 0 => a 0 0
  | s+1, 0 => a (s+1) 0 + resolve a s 0
  | 0, k+1 => a 0 (k+1) + resolve a 0 k
  | s+1, k+1 => a (s+1) (k+1) + resolve a s (k+1) + resolve a (s+1) k
termination_by s k => s+k

theorem resolve_rec (a : Series) (s k : Nat) :
    resolve a s k = a s k + Y (resolve a) s k + Z (resolve a) s k := by
  cases s <;> cases k <;> rw [resolve] <;> simp [Y, Z]

theorem unique (a f : Series)
    (h : ∀ s k, f s k = a s k + Y f s k + Z f s k) : f = resolve a := by
  funext s k
  induction s generalizing k with
  | zero =>
    induction k with
    | zero => rw [h, resolve_rec]; rfl
    | succ k ih => rw [h, resolve_rec]; simp only [Y, Z, ih]
  | succ s ih =>
    induction k with
    | zero => rw [h, resolve_rec]; simp only [Y, Z, ih]
    | succ k ih' => rw [h, resolve_rec]; simp only [Y, Z, ih, ih']

def H2 := resolve H
def H3 := resolve H2
def U : Series := fun _ k => if k = 0 then 1 else 0
def U2 : Series := fun s k => if k = 0 then Int.ofNat s + 1 else 0

theorem H2_rec (s k : Nat) : H2 s k = H s k + Y H2 s k + Z H2 s k :=
  resolve_rec H s k

theorem H3_rec (s k : Nat) : H3 s k = H2 s k + Y H3 s k + Z H3 s k :=
  resolve_rec H2 s k

theorem U2_formula (s k : Nat) : U2 s k = if k = 0 then (s : Int) + 1 else 0 := rfl

theorem U_rec (s k : Nat) : U s k = one s k + Y U s k := by
  cases s <;> cases k <;> simp [U, one, Y]

theorem U2_rec (s k : Nat) : U2 s k = U s k + Y U2 s k := by
  cases s <;> cases k <;> simp [U2, U, Y] <;> omega

/-- Multiplying by 1-y-z, and by the specialization 1-y. -/
def denom (f : Series) : Series := fun s k => f s k - Y f s k - Z f s k
def denomY (f : Series) : Series := fun s k => f s k - Y f s k

theorem denom_resolve (a : Series) : denom (resolve a) = a := by
  funext s k
  unfold denom
  have := resolve_rec a s k
  omega

theorem inverse : denom H = one := by
  rw [unique one H H_rec, denom_resolve]

theorem inverse_powers :
    denom (denom H2) = one ∧ denom (denom (denom H3)) = one ∧
    denomY (denomY U2) = one := by
  have hu : denomY U = one := by
    funext s k
    unfold denomY
    have := U_rec s k
    omega
  have hu2 : denomY U2 = U := by
    funext s k
    unfold denomY
    have := U2_rec s k
    omega
  simp only [H3, H2, denom_resolve, inverse, hu2, hu, and_self]

/-- The m-th homogeneous polynomial (y+z)^m. -/
def power : Nat → Series
  | 0 => one
  | m+1 => fun s k => Y (power m) s k + Z (power m) s k

theorem expansion (m s k : Nat) :
    power m s k = if m = s+k then H s k else 0 := by
  induction m generalizing s k with
  | zero =>
    cases s <;> cases k <;> simp [power, one, H, D05.binom]
  | succ m ih =>
    rw [power, H_rec s k]
    cases s <;> cases k <;> simp only [Y, Z, ih, one]
    all_goals (repeat' split) <;> omega

def partialSum : Nat → Series
  | 0 => power 0
  | m+1 => fun s k => partialSum m s k + power (m+1) s k

theorem cutoff (m s k : Nat) :
    partialSum m s k = if s+k ≤ m then H s k else 0 := by
  induction m with
  | zero =>
    rw [partialSum, expansion]
    (repeat' split) <;> omega
  | succ m ih =>
    simp only [partialSum, ih, expansion]
    (repeat' split) <;> omega

/-- At degree s+k the sum of the geometric series has stabilized. -/
theorem stable (m s k : Nat) (h : s+k ≤ m) :
    partialSum m s k = (D05.binom (s+k) k : Int) := by
  simp [cutoff, h, H]

/-- Formal partial derivatives lower the corresponding exponent. -/
def dy (f : Series) : Series := fun s k => (Int.ofNat s + 1) * f (s+1) k
def dz (f : Series) : Series := fun s k => (Int.ofNat k + 1) * f s (k+1)

/-- Multiplication by the selected variable restores the original exponent,
    including at exponent zero. -/
theorem multiplier (f : Series) (s k : Nat) :
    Y (dy f) s k = (s : Int) * f s k := by
  cases s <;> simp [Y, dy]

theorem mixed_multiplier (f : Series) (s k : Nat) :
    Y (Z (dy (dz f))) s k = (s : Int) * k * f s k := by
  cases s <;> cases k <;> simp [Y, Z, dy, dz, Int.mul_assoc]

private theorem dy_rec (a f : Series)
    (h : ∀ s k, f s k = a s k + Y f s k + Z f s k) (s k : Nat) :
    dy f s k = dy a s k + f s k + Y (dy f) s k + Z (dy f) s k := by
  have e := congrArg (fun x : Int => (Int.ofNat s + 1) * x) (h (s+1) k)
  cases s <;> cases k <;>
    simp only [dy, Y, Z, Int.mul_add, Int.add_mul, Int.one_mul, Int.mul_zero,
      Int.ofNat_eq_natCast, Int.natCast_succ, Int.natCast_zero, Int.zero_mul] at e ⊢ <;> omega

private theorem dz_rec (a f : Series)
    (h : ∀ s k, f s k = a s k + Y f s k + Z f s k) (s k : Nat) :
    dz f s k = dz a s k + f s k + Y (dz f) s k + Z (dz f) s k := by
  have e := congrArg (fun x : Int => (Int.ofNat k + 1) * x) (h s (k+1))
  cases s <;> cases k <;>
    simp only [dz, Y, Z, Int.mul_add, Int.add_mul, Int.one_mul, Int.mul_zero,
      Int.ofNat_eq_natCast, Int.natCast_succ, Int.natCast_zero, Int.zero_mul] at e ⊢ <;> omega

theorem dy_H : dy H = H2 := by
  apply unique
  intro s k
  rw [dy_rec one H H_rec s k]
  have h : dy one s k = 0 := by simp [dy, one]
  rw [h, Int.zero_add]

theorem dz_H : dz H = H2 := by
  apply unique
  intro s k
  rw [dz_rec one H H_rec s k]
  have h : dz one s k = 0 := by cases s <;> simp [dz, one]
  rw [h, Int.zero_add]

theorem mixed : dy (dz H) = fun s k => 2 * H3 s k := by
  rw [dz_H]
  apply Eq.trans (b := resolve (fun s k => 2 * H2 s k))
  · apply unique
    intro s k
    have h := dy_rec H H2 H2_rec s k
    rw [dy_H] at h
    omega
  · symm
    apply unique
    intro s k
    have h := H3_rec s k
    cases s <;> cases k <;> simp only [Y, Z] at h ⊢ <;> omega

/-- The all-unit contribution occurs once for k=0 and vanishes otherwise. -/
theorem correction (s k : Nat) :
    Y U2 s k = if k = 0 then (s : Int) else 0 := by
  cases s <;> cases k <;> simp [U2, Y]

/-- Twice the corrected expression, to keep the mixed derivative exact.
    W is enumerated from the actual marked positions and full colorings. -/
theorem weighted (s k : Nat) :
    2 * W s k = 4 * Y (dy H) s k + Y (Z (dy (dz H))) s k - 2 * Y U2 s k := by
  rw [correction, multiplier, mixed_multiplier]
  cases k with
  | zero =>
    simp [W, H, Coeff.fixed_zero, D05.binom]
    omega
  | succ k =>
    have h := congrArg Int.ofNat (ReversalSum.fixedCountsReversalTotal s (k+1) (by omega))
    change 2 * W s (k+1) = (4 + ((k+1 : Nat) : Int)) * s * H s (k+1) at h
    rw [h, Int.add_mul, Int.add_mul, Int.mul_comm ((k+1 : Nat) : Int) (s : Int),
      Int.mul_assoc 4]
    simp

/-- The mixed term is even coefficient by coefficient. -/
theorem mixed_shift (s k : Nat) :
    Y (Z (dy (dz H))) s k = 2 * Y (Z H3) s k := by
  rw [mixed]
  cases s <;> cases k <;> simp [Y, Z]

/-- The two terms from the derivatives and the duplicated all-unit term. -/
theorem evaluated (s k : Nat) :
    W s k = 2 * Y H2 s k + Y (Z H3) s k - Y U2 s k := by
  have h := weighted s k
  rw [mixed_shift, dy_H] at h
  omega

theorem no_mark (k : Nat) : W 0 k = 0 := by
  rw [evaluated]
  simp [Y]

theorem all_units (s : Nat) : W s 0 = (s : Int) := by
  simp [W, Coeff.fixed_zero]

end Bivariate

#print axioms Bivariate.unique
#print axioms Bivariate.inverse
#print axioms Bivariate.inverse_powers
#print axioms Bivariate.expansion
#print axioms Bivariate.stable
#print axioms Bivariate.multiplier
#print axioms Bivariate.mixed_multiplier
#print axioms Bivariate.dy_H
#print axioms Bivariate.dz_H
#print axioms Bivariate.mixed
#print axioms Bivariate.correction
#print axioms Bivariate.weighted
#print axioms Bivariate.mixed_shift
#print axioms Bivariate.evaluated
#print axioms Bivariate.no_mark
#print axioms Bivariate.all_units
