import Alternation
import Weights
import Paths

/- The coefficient formula is for the same paths, colors, and marks
   as the ungrouped enumeration. No equality of cardinalities is used
   as a substitute for equality of the underlying sets. -/
namespace MarkedPaths

theorem color_rule (xs : List Bool) :
    Coeff.alternating xs ↔ Alternation.Alternates xs := by
  induction xs with
  | nil => exact iff_of_true (by trivial) Alternation.alternating_nil
  | cons b xs ih =>
    rw [Alternation.alternating_cons, ← ih]
    cases xs with
    | nil => simp [Coeff.alternating]
    | cons a t =>
      simp [Coeff.alternating, eq_comm]

theorem colors (w : Paths.Word) (c : Coeff.Colored) :
    c ∈ Coeff.colorings w ↔ Alternation.Valid w c := by
  rw [Coeff.mem_colorings, color_rule]
  rfl

theorem regroup (n : Nat) : (Paths.words n).Perm (Coeff.paths n) := by
  apply (List.perm_ext_iff_of_nodup (Paths.nodup_words n) (Coeff.nodup_paths n)).mpr
  intro w
  rw [Paths.mem_words, Coeff.mem_paths, (Paths.counts w).2]

theorem sum_preserved {u v : List Nat} (h : u.Perm v) : u.sum = v.sum := by
  induction h with
  | nil => rfl
  | cons _ _ ih => rw [List.sum_cons, List.sum_cons, ih]
  | swap => simp only [List.sum_cons, Nat.add_left_comm]
  | trans _ _ ih₁ ih₂ => exact ih₁.trans ih₂

def weightSum (n : Nat) := ((Paths.words n).map Coeff.weight).sum

theorem weight_eq (n : Nat) : weightSum n = Coeff.total n :=
  sum_preserved ((regroup n).map Coeff.weight)

theorem coefficient (n : Nat) :
    (weightSum n : Rat) = (n : Rat) + ((List.range' 1 (n / 2)).map (fun k =>
      (D05.binom (n-k) k : Rat) * ((n-2*k : Nat) : Rat) * (2 + (k : Rat) / 2))).sum := by
  rw [weight_eq, Coeff.A09]

end MarkedPaths

#print axioms MarkedPaths.color_rule
#print axioms MarkedPaths.colors
#print axioms MarkedPaths.regroup
#print axioms MarkedPaths.weight_eq
#print axioms MarkedPaths.coefficient
