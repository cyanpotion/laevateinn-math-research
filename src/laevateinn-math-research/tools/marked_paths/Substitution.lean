import Bivariate
import MarkedSeries

/- C13, v003. Substitute y = x and z = x² coefficient by coefficient.
   No infinite sum is rearranged. The two inverse series are identified
   by their recurrences, independently of the ordered-pair proof. -/
namespace Substitution
open B01
open Bivariate (Y Z H H2 H3 U2 W)

abbrev Bi := Bivariate.Series

/-- The second coordinate k identifies the pair uniquely. -/
theorem index_iff (s k n : Nat) :
    s + 2*k = n ↔ k ∈ List.range (n/2 + 1) ∧ s = n - 2*k := by
  rw [List.mem_range]
  omega

def sub (f : Bi) (n : Nat) : Int :=
  sum (n/2 + 1) (fun k => f (n-2*k) k)

theorem sub_congr (f g : Bi) (n : Nat)
    (agree : ∀ s k, s + 2*k = n → f s k = g s k) : sub f n = sub g n := by
  unfold sub sum
  apply congrArg List.sum
  apply List.map_congr_left
  intro k hk
  exact agree _ _ ((index_iff _ _ _).mpr ⟨hk, rfl⟩)

/-- Any truncation in total degree at or above n gives the exact coefficient. -/
theorem cutoff (f : Bi) (m n : Nat) (h : n ≤ m) :
    sub (fun s k => if s+k ≤ m then f s k else 0) n = sub f n := by
  apply sub_congr
  intro s k he
  rw [ite_eq_left (by omega)]

/-- Separate k = 0. Every further double step accounts for two degrees. -/
theorem sub_step (f : Bi) (n : Nat) :
    sub f (n+2) = f (n+2) 0 + sub (fun s k => f s (k+1)) n := by
  unfold sub
  rw [sum_succ, show (n+2)/2 = n/2 + 1 by omega]
  simp only [Nat.mul_zero, Nat.sub_zero, Nat.mul_succ, Nat.add_sub_add_right]

theorem sub_Y (f : Bi) : sub (Y f) = shift (sub f) := by
  funext n
  induction n using Nat.strongRecOn generalizing f with
  | ind n ih =>
    match n with
    | 0 | 1 | 2 => simp [sub, sum, Y, shift, List.range_succ]
    | n+3 =>
      rw [sub_step, Y, shift, sub_step]
      have hy : (fun s k => Y f s (k+1)) = Y (fun s k => f s (k+1)) := by
        funext s k
        cases s <;> rfl
      rw [hy, ih (n+1) (by omega), shift]

theorem sub_Z (f : Bi) : sub (Z f) = shift (shift (sub f)) := by
  funext n
  match n with
  | 0 | 1 => simp [sub, sum, Z, shift, List.range_succ]
  | n+2 => rw [sub_step, Z, Int.zero_add, shift, shift]; rfl

theorem sub_YZ (f : Bi) :
    sub (Y (Z f)) = conv MarkedSeries.x3 (sub f) := by
  have h (a b : Series) : conv (shift a) b = shift (conv a b) := funext (conv_shift a b)
  rw [sub_Y, sub_Z, MarkedSeries.x3, conv_x, conv_x, h, h, conv_x]

theorem sub_add (f g : Bi) (n : Nat) :
    sub (fun s k => f s k + g s k) n = sub f n + sub g n :=
  sum_add _ (fun k => f (n-2*k) k) (fun k => g (n-2*k) k)

theorem sub_minus (f g : Bi) (n : Nat) :
    sub (fun s k => f s k - g s k) n = sub f n - sub g n := by
  have h := sub_add (fun s k => f s k - g s k) g n
  simp only [Int.sub_add_cancel] at h
  rw [h, Int.add_sub_cancel]

private theorem sub_axis (f : Bi) (h : ∀ s k, f s (k+1) = 0) (n : Nat) :
    sub f n = f n 0 := by
  unfold sub
  rw [sum_succ]
  simp only [h, sum_zero, Nat.mul_zero, Nat.sub_zero, Int.add_zero]

theorem sub_one : sub Bivariate.one = one := by
  funext n
  rw [sub_axis _ (by intro s k; cases s <;> rfl)]
  cases n <;> rfl

/-- x^n in the univariate product T b satisfies the same two-step recurrence. -/
private theorem product_rec (b : Series) (n : Nat) :
    conv T b n = b n + shift (conv T b) n + shift (shift (conv T b)) n := by
  have ht : T = plus (plus one (shift T)) (shift (shift T)) := by
    funext i
    have h := conv_denom T i
    rw [inverse] at h
    unfold plus
    omega
  calc
    conv T b n = conv (plus (plus one (shift T)) (shift (shift T))) b n :=
      congrArg (fun a => conv a b n) ht
    _ = _ := by
      rw [conv_plus, conv_plus, conv_one, conv_shift, conv_shift]
      exact congrArg (fun a => b n + shift (conv T b) n + shift a n)
        (funext (conv_shift T b))

private theorem unique_rec (a b : Series)
    (h : ∀ n, a n = b n + shift a n + shift (shift a) n) : a = conv T b := by
  funext n
  induction n using Nat.strongRecOn with
  | ind n ih =>
    rw [h n, product_rec]
    match n with
    | 0 => rfl
    | 1 => rw [shift, shift, ih 0 (by decide)]; rfl
    | n+2 =>
      simp only [shift, ih (n+1) (by omega), ih n (by omega)]

private theorem sub_rec (f g : Bi)
    (recurrence : ∀ s k, f s k = g s k + Y f s k + Z f s k) :
    sub f = conv T (sub g) := by
  apply unique_rec
  intro n
  have h := congrArg (fun a => sub a n) (funext fun s => funext (recurrence s))
  exact h.trans (by rw [sub_add, sub_add, sub_Y, sub_Z])

theorem sub_H : sub H = T := by
  rw [sub_rec H Bivariate.one Bivariate.H_rec, sub_one]
  apply Eq.symm
  apply unique_rec
  intro n
  have h := conv_denom T n
  rw [inverse] at h
  omega

theorem stable (m n : Nat) (h : n ≤ m) : sub (Bivariate.partialSum m) n = T n := by
  have trunc : Bivariate.partialSum m = fun s k => if s+k ≤ m then H s k else 0 :=
    funext fun s => funext (Bivariate.cutoff m s)
  rw [trunc, cutoff _ _ _ h, sub_H]

theorem sub_H2 : sub H2 = conv T T := by
  rw [sub_rec H2 H Bivariate.H2_rec, sub_H]

theorem sub_H3 : sub H3 = conv T (conv T T) := by
  rw [sub_rec H3 H2 Bivariate.H3_rec, sub_H2]

theorem sub_U2 : sub U2 = conv MarkedSeries.U MarkedSeries.U := by
  funext n
  rw [sub_axis _ (by intro s k; simp [Bivariate.U2_formula]), Bivariate.U2_formula]
  simp only [↓reduceIte, conv, MarkedSeries.U, Int.one_mul, MarkedSeries.sum_ones]
  rfl

private theorem cast_sum (ks : List Nat) (f : Nat → Nat) :
    (ks.map (fun k => Int.ofNat (f k))).sum = Int.ofNat (ks.map f).sum := by
  induction ks with
  | nil => rfl
  | cons k ks ih =>
    rw [List.map_cons, List.sum_cons, ih, List.map_cons, List.sum_cons]
    rfl

/-- The coefficient of x^n is the sum of the weights of actual colored marks. -/
theorem sub_W (n : Nat) : sub W n = Int.ofNat (Coeff.total n) := by
  have hr : List.range' 1 (n/2) = (List.range (n/2)).map Nat.succ := by
    rw [List.range'_eq_map_range]
    apply List.map_congr_left
    intro k _
    omega
  rw [sub, sum_succ, Coeff.by_length, hr, List.map_map]
  simp only [W, Nat.mul_zero, Nat.sub_zero, Coeff.fixed_zero, sum, Function.comp_def]
  rw [cast_sum _ (fun k => Coeff.fixed (n-2*(k+1)) (k+1))]
  rfl

theorem sub_evaluated (n : Nat) :
    sub (fun s k => 2 * Y H2 s k + Y (Z H3) s k - Y U2 s k) n =
      2 * conv x (conv T T) n -
      conv x (conv MarkedSeries.U MarkedSeries.U) n +
      conv MarkedSeries.x3 (conv T (conv T T)) n := by
  simp only [Int.two_mul]
  rw [sub_minus, sub_add, sub_add, sub_YZ, sub_Y, sub_Y, sub_H2,
    sub_H3, sub_U2, conv_x, conv_x]
  omega

/-- Second derivation of [x^n]A, now from the bivariate partial derivatives. -/
theorem coefficient (n : Nat) :
    Int.ofNat (Coeff.total n) = 2 * conv x (conv T T) n -
      conv x (conv MarkedSeries.U MarkedSeries.U) n +
      conv MarkedSeries.x3 (conv T (conv T T)) n := by
  rw [← sub_W, ← sub_evaluated]
  exact sub_congr _ _ n (fun s k _ => Bivariate.evaluated s k)

end Substitution

#print axioms Substitution.index_iff
#print axioms Substitution.sub_congr
#print axioms Substitution.cutoff
#print axioms Substitution.sub_step
#print axioms Substitution.sub_Y
#print axioms Substitution.sub_Z
#print axioms Substitution.sub_YZ
#print axioms Substitution.sub_add
#print axioms Substitution.sub_minus
#print axioms Substitution.sub_one
#print axioms Substitution.sub_H
#print axioms Substitution.stable
#print axioms Substitution.sub_H2
#print axioms Substitution.sub_H3
#print axioms Substitution.sub_U2
#print axioms Substitution.sub_W
#print axioms Substitution.sub_evaluated
#print axioms Substitution.coefficient
