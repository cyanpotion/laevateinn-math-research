import ReversalSum

/-!
V2C31. Reversal carries the unique marked S and every color. Classify the
fixed points in the same enumeration used to sum the reversal identity.
-/
namespace Nonfixed
open Coeff ReversalSum

/-- The middle S is the mark, with n unmarked units on each side. -/
def center (n : Nat) : Point := (List.replicate n none, List.replicate n none)

private theorem unitsOnly (c : Colored) (h : (erase c).count true = 0) :
    c = List.replicate ((erase c).count false) none := by
  induction c with
  | nil => rfl
  | cons a c ih =>
    cases a with
    | some b => simp [erase] at h
    | none =>
      have ht : (erase c).count true = 0 := by simpa [erase] using h
      simpa [erase, List.replicate_succ] using congrArg (List.cons none) (ih ht)

/-- Every odd all-unit word admits the central mark, including a single S. -/
theorem centerFixed (n : Nat) :
    center n ∈ points (2*n+1) 0 ∧ rev (center n) = center n := by
  simp [mem_points, center, join, rev, erase, List.count_append, List.count_replicate, alternating]
  omega

/-- A fixed point exists only for an odd all-unit word, at its middle unit. -/
theorem fixed_iff (p : Point) (s k : Nat) :
    p ∈ points s k ∧ rev p = p ↔ k = 0 ∧ s % 2 = 1 ∧ p = center (s/2) := by
  constructor
  · rintro ⟨hp, he⟩
    -- Equal halves force even k, and positive even k would swap the first color.
    have hk : k = 0 := Nat.eq_zero_of_not_pos (fun h => noFixedPoint h hp he)
    obtain ⟨hs, hd, _⟩ := (mem_points p s k).mp hp
    have hr : p.1.reverse = p.2 := congrArg Prod.snd he
    simp [join, erase, ← hr, List.count_append, hk] at hs hd
    have hu : p.1 = List.replicate (s/2) none := by
      rw [show s/2 = (erase p.1).count false by unfold erase; omega]
      exact unitsOnly p.1 hd
    exact ⟨hk, by omega, Prod.ext hu (by simp [center, ← hr, hu])⟩
  · rintro ⟨rfl, hs, rfl⟩
    have hc := centerFixed (s/2)
    rwa [show 2*(s/2)+1 = s by omega] at hc

/-- In particular, the enumerator contains the central mark exactly once. -/
theorem fixedList (s k : Nat) :
    (points s k).filter (fun p => rev p == p) =
      if k = 0 ∧ s % 2 = 1 then [center (s/2)] else [] := by
  split
  · next h =>
    have hn := List.Pairwise.filter (fun p => rev p == p) (nodup_points s k)
    apply List.perm_singleton.mp
    apply (List.perm_ext_iff_of_nodup hn (by simp)).mpr
    intro p
    simp only [List.mem_filter, beq_iff_eq, fixed_iff, h.1, h.2, true_and, List.mem_singleton]
  · next h =>
    apply List.filter_eq_nil_iff.mpr
    intro p hp he
    have hh := (fixed_iff p s k).mp ⟨hp, eq_of_beq he⟩
    exact h ⟨hh.1, hh.2.1⟩

/-- At the only possible fixed mark the paired weight identity reduces to 2 = 2. -/
theorem fixedWeight {p : Point} {s k : Nat} (hp : p ∈ points s k) (he : rev p = p) :
    value p = 1 ∧ reds p = 0 := by
  rw [((fixed_iff p s k).mp ⟨hp, he⟩).2.2]
  simp [value, reds, center, join, List.count_append, List.count_replicate]

end Nonfixed

#print axioms Nonfixed.centerFixed
#print axioms Nonfixed.fixed_iff
#print axioms Nonfixed.fixedList
#print axioms Nonfixed.fixedWeight
