import FirstSum
import Substitution

/- Distinguish pointing an S from pointing at a unit of geometric length.
   Record exactly which coloring conditions are needed to sum the reversal. -/
namespace Pointing
open ReversalSum
open Substitution (sub)
open Bivariate (Y Z dy dz)

def derivative (f : B01.Series) : B01.Series :=
  fun n => (Int.ofNat n + 1) * f (n+1)

theorem length_multiplier (f : B01.Series) (n : Nat) :
    B01.shift (derivative f) n = (n : Int) * f n := by
  cases n <;> simp [B01.shift, derivative]

private theorem sub_scalar (f : Bivariate.Series) (c : Int) (n : Nat) :
    sub (fun s k => c * f s k) n = c * sub f n := by
  unfold sub B01.sum
  induction List.range (n/2 + 1) with
  | nil => simp
  | cons k ks ih => rw [List.map_cons, List.sum_cons, List.map_cons, List.sum_cons, Int.mul_add, ih]

/-- V3C3. Before substitution, y∂y counts only the S positions. After
    substitution, x∂x counts two extra positions for every double step. -/
theorem partialPointing (f : Bivariate.Series) (n : Nat) :
    B01.shift (derivative (sub f)) n =
      sub (Y (dy f)) n + 2 * sub (Z (dz f)) n := by
  rw [length_multiplier, ← sub_scalar, ← sub_scalar, ← Substitution.sub_add]
  apply Substitution.sub_congr
  intro s k he
  have z : Z (dz f) s k = (k : Int) * f s k := by cases k <;> simp [Z, dz]
  rw [z, Bivariate.multiplier, ← he, Int.natCast_add, Int.natCast_mul,
    Int.add_mul, Int.mul_assoc]
  rfl

/-- A D alone has two geometric positions and no eligible S. -/
theorem doubleOnly :
    (Extras.splits false [true]).length = 0 ∧
    (Extras.splits false [true]).length + 2 * (Extras.splits true [true]).length = 2 := by
  decide

theorem reversalExample :
    let p : Point := ([some true], [some false])
    p ∈ points 1 2 ∧ rev p = ([some false], [some true]) ∧
    value p = 2 ∧ value (rev p) = 1 ∧ value p + value (rev p) = 3 ∧ reds p = 1 := by
  decide

/-- V3C31. The identity also applies to fixed marks. A single marked
    unit realizes this boundary outside the positive-double family. -/
theorem fixedMark (p : Point) (h : rev p = p) : 2 * value p = 2 + reds p := by
  have hp := pair p
  rw [h, ← Nat.two_mul] at hp
  exact hp

theorem fixedExample :
    let p : Point := ([], [])
    p ∈ points 1 0 ∧ rev p = p ∧ value p = 1 ∧ reds p = 0 := by
  decide

private theorem perm_total {xs ys : List Nat} (h : xs.Perm ys) : xs.sum = ys.sum := by
  induction h with
  | nil => rfl
  | cons _ _ ih => simp only [List.sum_cons, ih]
  | swap => simp only [List.sum_cons, Nat.add_left_comm]
  | trans _ _ ih₁ ih₂ => exact ih₁.trans ih₂

/-- V3C42. For any finite family closed under color-preserving reversal,
    the size and the total red count determine the total weight. No
    alternation or independent choice of colors at the cut is assumed. -/
theorem coloringProofConditions (ps : List Point) (hd : ps.Nodup)
    (hc : ∀ p ∈ ps, rev p ∈ ps) :
    2 * (ps.map value).sum = 2 * ps.length + (ps.map reds).sum := by
  have perm : (ps.map rev).Perm ps := by
    have hi : Function.Injective rev := by
      intro p q e
      simpa only [rev_rev] using congrArg rev e
    have hn : (ps.map rev).Nodup :=
      List.pairwise_map.mpr (List.Pairwise.imp (fun h e => h (hi e)) hd)
    apply (List.perm_ext_iff_of_nodup hn hd).mpr
    intro p
    constructor
    · intro hp
      obtain ⟨q, hq, rfl⟩ := List.mem_map.mp hp
      exact hc q hq
    · exact fun hp => List.mem_map.mpr ⟨rev p, hc p hp, rev_rev p⟩
  rw [Nat.two_mul]
  have both (xs : List Point) :
      (xs.map value).sum + ((xs.map rev).map value).sum =
        2 * xs.length + (xs.map reds).sum := by
    induction xs with
    | nil => rfl
    | cons p xs ih =>
      have := pair p
      simp only [List.map_cons, List.sum_cons, List.length_cons]
      omega
  simpa only [perm_total (perm.map value)] using both ps

/-- Equate the two actual enumerations at fixed counts, including zero. -/
theorem sameObjects (s k : Nat) :
    ((points s k).map value).sum =
      ProductCount.base s k + (RestorePositions.objects s k).length := by
  rw [sum_eq_fixed, FirstSum.fixed_objects]

end Pointing

#print axioms Pointing.length_multiplier
#print axioms Pointing.partialPointing
#print axioms Pointing.doubleOnly
#print axioms Pointing.reversalExample
#print axioms Pointing.fixedMark
#print axioms Pointing.fixedExample
#print axioms Pointing.coloringProofConditions
#print axioms Pointing.sameObjects
