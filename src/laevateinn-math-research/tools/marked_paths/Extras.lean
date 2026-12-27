import Weights

/-!
V3C21–23, first proof. For each marked S, count every choice of an earlier
red D. Two occurrences of S or of D remain distinct even if adjacent.
-/
namespace Extras
open D05 Coeff

private def push {α : Type} (a : α) (p : List α × List α) := (a :: p.1, p.2)

/-- Split once at each occurrence of the specified letter. -/
def splits {α : Type} [BEq α] (a : α) : List α → List (List α × List α)
  | [] => []
  | b :: w =>
    let tail := (splits a w).map (push b)
    if b == a then ([], w) :: tail else tail

theorem mem_splits {α : Type} [BEq α] [LawfulBEq α] (a : α) (w : List α)
    (p : List α × List α) : p ∈ splits a w ↔ p.1 ++ a :: p.2 = w := by
  induction w generalizing p with
  | nil => simp [splits]
  | cons b w ih =>
    rcases p with ⟨_ | ⟨x, u⟩, v⟩ <;> by_cases h : b = a <;>
      simp [splits, h, List.mem_map, ih, Prod.exists, push, ← and_assoc]
    all_goals simp_all [and_comm, eq_comm]

private theorem unique_map {α β : Type} {xs : List α} {f : α → β}
    (hf : Function.Injective f) (hx : xs.Nodup) : (xs.map f).Nodup :=
  List.pairwise_map.mpr (List.Pairwise.imp (fun h e => h (hf e)) hx)

theorem nodup_splits {α : Type} [BEq α] (a : α) (w : List α) :
    (splits a w).Nodup := by
  induction w with
  | nil => simp [splits]
  | cons b w ih =>
    have hi : Function.Injective (push b) := by
      rintro ⟨u, v⟩ ⟨x, y⟩
      simp [push]
    have hm := unique_map hi ih
    rw [splits]
    dsimp only
    split
    · exact List.nodup_cons.mpr ⟨by simp [List.mem_map, push], hm⟩
    · exact hm

theorem length_splits {α : Type} [BEq α] (a : α) (w : List α) :
    (splits a w).length = w.count a := by
  induction w with
  | nil => rfl
  | cons b w ih =>
    simp [splits, List.count_cons]
    split <;> simp [ih]

private def choices (p : Word × Word) : List (Word × Word × Word) :=
  (splits true p.1).map (fun q => (q.1, q.2, p.2))

/-- Enumerate the S mark first, then a D strictly in its prefix. -/
def extras (w : Word) : List (Word × Word × Word) :=
  (splits false w).foldr (fun p xs => choices p ++ xs) []

private theorem extras_eq (w : Word) :
    extras w = (splits false w).flatMap choices := by
  unfold extras
  induction splits false w with
  | nil => rfl
  | cons p ps ih => rw [List.foldr_cons, ih, List.flatMap_cons]

private def singleCut (x : Word × Word × Word) : Word × Word :=
  (x.1 ++ true :: x.2.1, x.2.2)

private theorem mem_choices (p : Word × Word) (x : Word × Word × Word) :
    x ∈ choices p ↔ singleCut x = p := by
  rcases p with ⟨u, v⟩
  rcases x with ⟨a, b, c⟩
  simp [choices, List.mem_map, mem_splits, singleCut, Prod.exists, ← and_assoc]
  all_goals simp [eq_comm]

theorem mem_extras (w : Word) (x : Word × Word × Word) :
    x ∈ extras w ↔ x.1 ++ true :: (x.2.1 ++ false :: x.2.2) = w := by
  simp only [extras_eq, List.mem_flatMap, mem_choices]
  constructor
  · rintro ⟨_, h, rfl⟩
    simpa [singleCut] using (mem_splits false w _).mp h
  · intro h
    exact ⟨singleCut x, (mem_splits false w _).mpr (by simpa [singleCut] using h), rfl⟩

theorem nodup_extras (w : Word) : (extras w).Nodup := by
  rw [extras_eq]
  have hn := nodup_splits false w
  generalize splits false w = ps at hn ⊢
  induction ps with
  | nil => simp
  | cons p ps ih =>
    obtain ⟨hp, ht⟩ := List.nodup_cons.mp hn
    rw [List.flatMap_cons, List.nodup_append]
    refine ⟨?_, ih ht, ?_⟩
    · apply unique_map _ (nodup_splits true p.1)
      rintro ⟨a, b⟩ ⟨c, d⟩
      simp
    · rintro x hx y hy rfl
      obtain ⟨q, hq, hy⟩ := List.mem_flatMap.mp hy
      have e := ((mem_choices q x).mp hy).symm.trans ((mem_choices p x).mp hx)
      exact hp (e ▸ hq)

/-- Both parts of a red cut lie strictly before the selected S. -/
def redBefore (b : Bool) (p : Word × Word) : List (Colored × Colored) :=
  splits (some true) (paint b p.1)

theorem mem_redBefore (b : Bool) (p : Word × Word) (q : Colored × Colored) :
    q ∈ redBefore b p ↔ q.1 ++ some true :: q.2 = paint b p.1 :=
  mem_splits _ _ _

/-- One weight per mark, in its original order. The offset r counts red
    steps already passed by the recursive traversal, initially zero. -/
theorem mark_weights (w : Word) (b : Bool) (r : Nat) :
    marks r (paint b w) =
      (splits false w).map (fun p => 1 + r + (redBefore b p).length) := by
  induction w generalizing b r with
  | nil => rfl
  | cons a w ih =>
    cases a with
    | false =>
      simpa [paint, marks, splits, List.map_map, Function.comp_def, push, redBefore,
        length_splits] using ih b r
    | true =>
      cases b
      · simpa [paint, marks, splits, List.map_map, Function.comp_def, push, redBefore,
          length_splits] using ih true r
      · simp [paint, marks, splits, List.map_map, Function.comp_def, push]
        rw [ih]
        apply List.map_congr_left
        intro p _
        simp [redBefore, length_splits, paint]
        omega

def eraseCut (q : Colored × Colored) : Word × Word := (erase q.1, erase q.2)

private theorem erase_paint (u : Word) (b : Bool) : (paint b u).map Option.isSome = u := by
  induction u generalizing b with
  | nil => rfl
  | cons a u ih => cases a <;> simp [paint, ih]

/-- The two lists of red choices partition the uncolored D cuts of the
    prefix. Retaining both sides identifies each selected D, not just its count. -/
theorem red_partition (u : Word) :
    (((splits (some true) (paint true u)).map eraseCut) ++
      ((splits (some true) (paint false u)).map eraseCut)).Perm (splits true u) := by
  induction u with
  | nil => simp [paint, splits]
  | cons a u ih =>
    cases a with
    | false =>
      simpa [paint, splits, List.map_map, Function.comp_def, eraseCut, erase, push]
        using ih.map (push false)
    | true =>
      have h := List.perm_append_comm.trans ih
      simpa [paint, splits, List.map_map, Function.comp_def, eraseCut, erase, push, erase_paint]
        using List.Perm.cons ([], u) (h.map (push true))

private theorem per_mark (p : Word × Word) :
    (redBefore true p).length + (redBefore false p).length = (choices p).length := by
  simpa only [redBefore, choices, List.length_append, List.length_map]
    using (red_partition p.1).length_eq

private theorem total_over_marks (ps : List (Word × Word)) :
    (ps.map (fun p => 1 + (redBefore true p).length)).sum +
      (ps.map (fun p => 1 + (redBefore false p).length)).sum =
        2 * ps.length + (ps.flatMap choices).length := by
  induction ps with
  | nil => rfl
  | cons p ps ih =>
    have := per_mark p
    simp only [List.map_cons, List.sum_cons, List.length_cons, List.flatMap_cons,
      List.length_append]
    omega

/-- At positive double count the two legal colorings contribute one unit
    each per S. The remainder counts the ordered D,S cuts exactly once. -/
theorem weight_extras (w : Word) (hk : 0 < w.count true) :
    weight w = 2 * w.count false + (extras w).length := by
  simp only [weight, colorings, ite_eq_right (Nat.ne_of_gt hk), List.map_cons, List.map_nil,
    List.sum_cons, List.sum_nil, Nat.add_zero, mark_weights, extras_eq]
  simpa only [length_splits] using total_over_marks (splits false w)

end Extras

#print axioms Extras.mem_splits
#print axioms Extras.nodup_splits
#print axioms Extras.length_splits
#print axioms Extras.mem_extras
#print axioms Extras.nodup_extras
#print axioms Extras.mem_redBefore
#print axioms Extras.mark_weights
#print axioms Extras.red_partition
#print axioms Extras.weight_extras
