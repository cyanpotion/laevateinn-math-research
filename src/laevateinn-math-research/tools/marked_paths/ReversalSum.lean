import Weights

/-!
V3C26–28 and V3C30–36. Reverse the *colored marked path* before summing. All the counts
below refer to the same list of marked objects, including both initial colors
when k > 0. No inversion statistic is needed for this proof.
-/
namespace ReversalSum
open Coeff D05

/-- A cut records the two sides of the marked S, each in reading order. -/
abbrev Point := Colored × Colored

def join (p : Point) : Colored := p.1 ++ none :: p.2
def rev (p : Point) : Point := (p.2.reverse, p.1.reverse)
def value (p : Point) : Nat := 1 + p.1.count (some true)
def reds (p : Point) : Nat := (join p).count (some true)

private def push (a : Option Bool) (p : Point) : Point := (a :: p.1, p.2)

def cuts : Colored → List Point
  | [] => []
  | none :: c => ([], c) :: (cuts c).map (push none)
  | some b :: c => (cuts c).map (push (some b))

private def expand {α β : Type} (xs : List α) (f : α → List β) : List β :=
  xs.foldr (fun x ys => f x ++ ys) []

def points (s k : Nat) : List Point :=
  expand (expand (words (s+k) k) colorings) cuts

private theorem points_eq (s k : Nat) :
    points s k = ((words (s+k) k).flatMap colorings).flatMap cuts := by
  have eq {α β : Type} (f : α → List β) (xs : List α) : expand xs f = xs.flatMap f := by
    unfold expand
    induction xs with
    | nil => rfl
    | cons x xs ih => rw [List.foldr_cons, ih, List.flatMap_cons]
  rw [points, eq, eq]

theorem mem_cuts (p : Point) (c : Colored) : p ∈ cuts c ↔ join p = c := by
  induction c generalizing p with
  | nil => simp [cuts, join]
  | cons a c ih =>
    rcases p with ⟨_ | ⟨x, u⟩, v⟩ <;> cases a <;>
      simp [cuts, List.mem_map, ih, Prod.exists, push, join, ← and_assoc]
    all_goals simp only [and_comm, eq_comm]

private theorem unique_map {α β : Type} {xs : List α} {f : α → β}
    (hf : Function.Injective f) (hx : xs.Nodup) : (xs.map f).Nodup :=
  List.pairwise_map.mpr (List.Pairwise.imp (fun h e => h (hf e)) hx)

private theorem unique_fibers {α β : Type} {xs : List α} (hx : xs.Nodup)
    (f : α → List β) (g : β → α) (hn : ∀ x, (f x).Nodup)
    (hg : ∀ x y, y ∈ f x → g y = x) : (xs.flatMap f).Nodup := by
  induction xs with
  | nil => simp
  | cons x xs ih =>
    obtain ⟨h, ht⟩ := List.nodup_cons.mp hx
    rw [List.flatMap_cons, List.nodup_append]
    refine ⟨hn x, ih ht, ?_⟩
    rintro y hy z hz rfl
    obtain ⟨a, ha, hz⟩ := List.mem_flatMap.mp hz
    have e : a = x := (hg a y hz).symm.trans (hg x y hy)
    exact h (e ▸ ha)

theorem nodup_cuts (c : Colored) : (cuts c).Nodup := by
  induction c with
  | nil => simp [cuts]
  | cons a c ih =>
    have h : Function.Injective (push a) := by
      rintro ⟨u, v⟩ ⟨w, z⟩
      simp [push]
    have hm := unique_map h ih
    cases a with
    | some b => exact hm
    | none =>
      apply List.nodup_cons.mpr
      exact ⟨by simp [List.mem_map, push], hm⟩

theorem nodup_points (s k : Nat) : (points s k).Nodup := by
  rw [points_eq]
  have hc := unique_fibers (nodup_words (s+k) k) colorings erase nodup_colorings
    (fun w c h => ((mem_colorings c w).mp h).1)
  exact unique_fibers hc cuts join nodup_cuts (fun c p => (mem_cuts p c).mp)

theorem mem_points (p : Point) (s k : Nat) :
    p ∈ points s k ↔
      (erase (join p)).count false = s ∧ (erase (join p)).count true = k ∧
      alternating ((join p).filterMap id) := by
  simp only [points_eq, List.mem_flatMap, mem_cuts, mem_colorings, mem_fixed]
  constructor
  · rintro ⟨_, ⟨_, ⟨hs, hk⟩, rfl, ha⟩, rfl⟩
    exact ⟨hs, hk, ha⟩
  · rintro ⟨hs, hk, ha⟩
    exact ⟨_, ⟨_, ⟨hs, hk⟩, rfl, ha⟩, rfl⟩

theorem rev_rev (p : Point) : rev (rev p) = p := by simp [rev]

theorem join_rev (p : Point) : join (rev p) = (join p).reverse := by
  simp [join, rev, List.reverse_append, List.append_assoc]

theorem reds_rev (p : Point) : reds (rev p) = reds p := by
  rw [reds, join_rev, List.count_reverse, reds]

private theorem doubles (c : Colored) : (c.filterMap id).length = (erase c).count true := by
  induction c with
  | nil => rfl
  | cons a c ih =>
    unfold erase at *
    cases a <;> simp [ih]

private theorem alternating_last (a : Bool) (xs : List Bool) (h : alternating (a :: xs)) :
    (a :: xs).reverse.head? = some (if xs.length % 2 = 0 then a else !a) := by
  induction xs generalizing a with
  | nil => rfl
  | cons b xs ih =>
    rw [List.reverse_cons, List.head?_append, ih b h.2, List.length_cons]
    have hn : a ≠ b := h.1
    split <;> split
    all_goals first | omega | cases a <;> cases b <;> first | rfl | contradiction

/-- V3C26. When k is positive the first double has a color. It changes
    under reversal exactly when the number of doubles is even. -/
theorem startingColor {s k : Nat} {p : Point} (hk : 0 < k) (hp : p ∈ points s k) :
    ∃ b : Bool, ((join p).filterMap id).head? = some b ∧
      ((join (rev p)).filterMap id).head? = some (if k % 2 = 1 then b else !b) := by
  obtain ⟨_, hc, ha⟩ := (mem_points p s k).mp hp
  have hl := (doubles (join p)).trans hc
  rw [join_rev, List.filterMap_reverse]
  cases he : (join p).filterMap id with
  | nil =>
    simp [he] at hl
    omega
  | cons b xs =>
    rw [he] at ha
    rw [he, List.length_cons] at hl
    refine ⟨b, rfl, ?_⟩
    simp only [alternating_last b xs ha, show k % 2 = 1 ↔ xs.length % 2 = 0 by omega]

/-- V3C27. Track each red double by letter index. The corresponding position
    is red in the reverse and occurs on the opposite side of the mark. -/
theorem reversalRedPartition (p : Point) (i : Nat) (hr : (join p)[i]? = some (some true)) :
    let j := (join p).length - 1 - i
    (join (rev p))[j]? = some (some true) ∧
      ((i < p.1.length ∧ (rev p).1.length < j) ∨
       (p.1.length < i ∧ j < (rev p).1.length)) := by
  have hi : i < (join p).length := by
    obtain ⟨h, _⟩ := List.getElem?_eq_some_iff.mp hr
    exact h
  have hn : i ≠ p.1.length := by
    rintro rfl
    simp [join] at hr
  dsimp only
  constructor
  · rw [join_rev, List.getElem?_reverse' (j := i) (by omega)]
    exact hr
  · simp only [join, List.length_append, List.length_cons, rev, List.length_reverse] at hi ⊢
    omega

private theorem alternating_snoc (xs : List Bool) (a b : Bool) :
    alternating (xs ++ [a, b]) ↔ alternating (xs ++ [a]) ∧ a ≠ b := by
  induction xs with
  | nil => simp [alternating]
  | cons c xs ih => cases xs <;> simp_all [alternating, and_assoc]

private theorem alternating_reverse (xs : List Bool) (ha : alternating xs) :
    alternating xs.reverse := by
  induction xs with
  | nil => exact ha
  | cons a xs ih =>
    cases xs with
    | nil => exact ha
    | cons b ys =>
      simp only [List.reverse_cons, List.append_assoc, List.cons_append, List.nil_append]
      exact (alternating_snoc ys.reverse b a).mpr ⟨by simpa using ih ha.2, Ne.symm ha.1⟩

theorem rev_mem {p : Point} {s k : Nat} (h : p ∈ points s k) : rev p ∈ points s k := by
  obtain ⟨hs, hk, ha⟩ := (mem_points p s k).mp h
  rw [mem_points, join_rev]
  simpa [erase] using And.intro hs (And.intro hk (alternating_reverse _ ha))

/-- Reversal permutes the entire sum, with no need to discard fixed points. -/
theorem rev_perm (s k : Nat) : ((points s k).map rev).Perm (points s k) := by
  have hi : Function.Injective rev := by
    intro p q e
    simpa only [rev_rev] using congrArg rev e
  have hn := nodup_points s k
  apply (List.perm_ext_iff_of_nodup (unique_map hi hn) hn).mpr
  intro p
  constructor
  · intro h
    obtain ⟨q, hq, rfl⟩ := List.mem_map.mp h
    exact rev_mem hq
  · exact fun h => List.mem_map.mpr ⟨rev p, rev_mem h, rev_rev p⟩

theorem pair (p : Point) : value p + value (rev p) = 2 + reds p := by
  simp [value, rev, reds, join, List.count_append]
  omega

/-- A fixed mark would force equally many doubles on both sides. The
    resulting positive even number of doubles forces the first color to flip. -/
theorem noFixedPoint {s k : Nat} {p : Point} (hk : 0 < k) (hp : p ∈ points s k) :
    rev p ≠ p := by
  intro he
  have hh : p.2.reverse = p.1 := congrArg Prod.fst he
  have hc := ((mem_points p s k).mp hp).2.1
  simp [join, erase, ← hh, List.count_append] at hc
  have hEven : k % 2 = 0 := by omega
  obtain ⟨b, h, h'⟩ := startingColor hk hp
  rw [he, h, hEven] at h'
  cases b <;> contradiction

private theorem sum_perm {xs ys : List Nat} (h : xs.Perm ys) : xs.sum = ys.sum := by
  induction h with
  | nil => rfl
  | cons _ _ ih => simp [ih]
  | swap => simp [Nat.add_left_comm]
  | trans _ _ ih₁ ih₂ => exact ih₁.trans ih₂

private theorem sum_pairs (ps : List Point) :
    (ps.map value).sum + ((ps.map rev).map value).sum =
      2 * ps.length + (ps.map reds).sum := by
  induction ps with
  | nil => rfl
  | cons p ps ih =>
    have hp := pair p
    simp only [List.map_cons, List.sum_cons, List.length_cons]
    omega

theorem summedReversalIdentity (s k : Nat) :
    2 * ((points s k).map value).sum =
      2 * (points s k).length + ((points s k).map reds).sum := by
  have h := sum_pairs (points s k)
  rw [sum_perm ((rev_perm s k).map value), ← Nat.two_mul] at h
  exact h

/-- Identify the weights of these cuts with the original list of mark weights. -/
theorem cut_weights (c : Colored) (r : Nat) :
    ((cuts c).map (fun p => value p + r)) = marks r c := by
  induction c generalizing r with
  | nil => rfl
  | cons a c ih =>
    cases a with
    | none =>
      simpa [cuts, marks, List.map_map, Function.comp_def, value, push] using ih r
    | some b =>
      cases b
      · simpa [cuts, marks, List.map_map, Function.comp_def, value, push] using ih r
      · simpa [cuts, marks, List.map_map, Function.comp_def, value, push,
          Nat.add_assoc, Nat.add_left_comm, Nat.add_comm] using ih (r+1)

private theorem sum_groups {α β : Type} (xs : List α) (f : α → List β) (g : β → Nat) :
    ((xs.flatMap f).map g).sum = (xs.map (fun x => ((f x).map g).sum)).sum := by
  induction xs with
  | nil => rfl
  | cons x xs ih =>
    rw [List.flatMap_cons, List.map_append, List.sum_append, ih, List.map_cons, List.sum_cons]

theorem sum_eq_fixed (s k : Nat) : ((points s k).map value).sum = fixed s k := by
  have hv (c : Colored) : (cuts c).map value = marks 0 c := cut_weights c 0
  rw [points_eq, sum_groups, sum_groups]
  simp only [hv]
  rfl

theorem length_cuts (c : Colored) : (cuts c).length = (erase c).count false := by
  simpa [length_marks] using congrArg List.length (cut_weights c 0)

private theorem sum_constant {α : Type} {xs : List α} {f : α → Nat} (n : Nat)
    (h : ∀ x ∈ xs, f x = n) : (xs.map f).sum = n * xs.length := by
  have hm : xs.map f = xs.map (Function.const α n) := List.map_congr_left h
  rw [hm, List.map_const, List.sum_replicate_nat, Nat.mul_comm]

private theorem erase_paint (w : Word) (b : Bool) : erase (paint b w) = w := by
  induction w generalizing b with
  | nil => rfl
  | cons a w ih =>
    cases a <;> simp [erase, paint, show ∀ b, (paint b w).map Option.isSome = w from ih]

theorem markedSetCardinality (s k : Nat) (hk : 0 < k) :
    (points s k).length = 2 * s * binom (s+k) k := by
  rw [points_eq, List.flatMap_assoc, List.length_flatMap, ← length_words (s+k) k]
  apply sum_constant
  intro w hw
  obtain ⟨hs, hc⟩ := (mem_fixed w s k).mp hw
  simp [colorings, hc, Nat.ne_of_gt hk, length_cuts, erase_paint, hs, Nat.two_mul]

/-- The two red counts may agree; both colorings are still enumerated. -/
theorem twoColorRedCounts (w : Word) :
    (paint true w).count (some true) = (w.count true + 1) / 2 ∧
    (paint false w).count (some true) = w.count true / 2 := by
  induction w with
  | nil => decide
  | cons a w ih => cases a <;> simp [paint] <;> omega

private theorem reds_at_marks (c : Colored) :
    ((cuts c).map reds).sum = c.count (some true) * (erase c).count false := by
  rw [← length_cuts]
  apply sum_constant
  intro p hp
  rw [reds, (mem_cuts p c).mp hp]

theorem totalRedCount (s k : Nat) (hk : 0 < k) :
    ((points s k).map reds).sum = s * k * binom (s+k) k := by
  rw [points_eq, List.flatMap_assoc, sum_groups, ← length_words (s+k) k]
  apply sum_constant
  intro w hw
  obtain ⟨hs, hc⟩ := (mem_fixed w s k).mp hw
  have h : (paint true w).count (some true) + (paint false w).count (some true) = k := by
    have := twoColorRedCounts w
    omega
  rw [sum_groups]
  simp [colorings, hc, Nat.ne_of_gt hk, reds_at_marks, erase_paint, hs, ← Nat.add_mul, h,
    Nat.mul_comm k s]

theorem fixedCountsReversalTotal (s k : Nat) (hk : 0 < k) :
    2 * fixed s k = (4+k) * s * binom (s+k) k := by
  have h := summedReversalIdentity s k
  rw [sum_eq_fixed, markedSetCardinality s k hk, totalRedCount s k hk] at h
  rw [h, Nat.add_mul, Nat.add_mul, Nat.mul_comm k s, ← Nat.mul_assoc, ← Nat.mul_assoc]

/-- V3C36. The k = 0 term contributes n via fixed_zero in by_length.
    A term with s = 0 vanishes. Doubling keeps odd k exact. -/
theorem secondFiniteSumProof (n : Nat) : 2 * total n = twiceFormula n := by
  rw [by_length, Nat.mul_add, twiceFormula]
  congr 1
  suffices ∀ ks : List Nat, (∀ k ∈ ks, 0 < k ∧ 2*k ≤ n) →
      2 * (ks.map (fun k => fixed (n-2*k) k)).sum =
        (ks.map (fun k => (4+k)*(n-2*k)*binom (n-k) k)).sum by
    apply this
    intro k hk
    have := List.mem_range'.mp hk
    omega
  intro ks h
  induction ks with
  | nil => rfl
  | cons k ks ih =>
    obtain ⟨hk, hn⟩ := h k (.head _)
    rw [List.map_cons, List.sum_cons, Nat.mul_add, fixedCountsReversalTotal _ _ hk,
      show n-2*k+k = n-k by omega, ih (fun j hj => h j (.tail _ hj))]
    rfl

end ReversalSum

#print axioms ReversalSum.mem_cuts
#print axioms ReversalSum.nodup_cuts
#print axioms ReversalSum.nodup_points
#print axioms ReversalSum.mem_points
#print axioms ReversalSum.rev_rev
#print axioms ReversalSum.join_rev
#print axioms ReversalSum.reds_rev
#print axioms ReversalSum.startingColor
#print axioms ReversalSum.reversalRedPartition
#print axioms ReversalSum.rev_mem
#print axioms ReversalSum.rev_perm
#print axioms ReversalSum.pair
#print axioms ReversalSum.noFixedPoint
#print axioms ReversalSum.summedReversalIdentity
#print axioms ReversalSum.cut_weights
#print axioms ReversalSum.sum_eq_fixed
#print axioms ReversalSum.length_cuts
#print axioms ReversalSum.markedSetCardinality
#print axioms ReversalSum.twoColorRedCounts
#print axioms ReversalSum.totalRedCount
#print axioms ReversalSum.fixedCountsReversalTotal
#print axioms ReversalSum.secondFiniteSumProof
