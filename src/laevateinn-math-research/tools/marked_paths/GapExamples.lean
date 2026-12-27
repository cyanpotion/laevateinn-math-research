import Gaps

/- V3C51–71, v003 body lines 169–221. Generate the gap vectors directly,
   then compare with the independent enumeration by words in Gaps. -/
namespace GapExamples
open Coeff Gaps

private def choices (f : Nat → List (List Nat)) : List Nat → List (List Nat)
  | [] => []
  | i :: is => f i ++ choices f is

private theorem choices_eq (f : Nat → List (List Nat)) (is : List Nat) :
    choices f is = is.flatMap f := by
  induction is with
  | nil => rfl
  | cons i is ih => rw [choices, ih, List.flatMap_cons]

/-- Choose each gap in increasing order, from left to right. The last
    gap receives all remaining single steps. -/
def table (s : Nat) : Nat → List (List Nat)
  | 0 => [[s]]
  | k + 1 => choices (fun i => (table (s-i) k).map (List.cons i)) (List.range (s+1))

private theorem table_succ (s k : Nat) :
    table s (k+1) = (List.range (s+1)).flatMap fun i =>
      (table (s-i) k).map (List.cons i) := by
  rw [table, choices_eq]

theorem mem_table (gs : List Nat) (s k : Nat) :
    gs ∈ table s k ↔ gs.length = k+1 ∧ gs.sum = s := by
  induction k generalizing s gs with
  | zero =>
    cases gs with
    | nil => simp [table]
    | cons i gs => cases gs <;> simp [table]
  | succ k ih =>
    cases gs with
    | nil => simp [table_succ]
    | cons i gs =>
      rw [table_succ, List.mem_flatMap]
      constructor
      · rintro ⟨j, hj, hm⟩
        obtain ⟨v, hv, h⟩ := List.mem_map.mp hm
        obtain ⟨rfl, rfl⟩ := List.cons.inj h
        obtain ⟨hl, hs⟩ := (ih v _).mp hv
        have := List.mem_range.mp hj
        rw [List.length_cons, List.sum_cons]
        omega
      · rintro ⟨hl, hs⟩
        rw [List.length_cons] at hl
        rw [List.sum_cons] at hs
        exact ⟨i, List.mem_range.mpr (by omega),
          List.mem_map.mpr ⟨gs, (ih gs _).mpr ⟨by omega, by omega⟩, rfl⟩⟩

theorem nodup_table (s k : Nat) : (table s k).Nodup := by
  induction k generalizing s with
  | zero => simp [table]
  | succ k ih =>
    rw [table_succ, List.Nodup, List.pairwise_flatMap]
    constructor
    · intro i _
      exact List.pairwise_map.mpr (List.Pairwise.imp
        (fun h e => h (List.cons.inj e).2) (ih (s-i)))
    · refine List.Pairwise.imp ?_ List.nodup_range
      intro i j hn x hx y hy he
      obtain ⟨u, _, rfl⟩ := List.mem_map.mp hx
      obtain ⟨v, _, rfl⟩ := List.mem_map.mp hy
      exact hn (List.cons.inj he).1

theorem table_perm (s k : Nat) : (table s k).Perm (vectors s k) := by
  apply (List.perm_ext_iff_of_nodup (nodup_table s k) (nodup_vectors s k)).mpr
  intro gs
  rw [mem_table, mem_vectors]

/-- The same gap formula counts actual mark positions in the two colorings.
    The condition k > 0 ensures that the colorings are distinct. -/
theorem table_total (s k : Nat) (hk : 0 < k) :
    ((table s k).map (score true 0)).sum + ((table s k).map (score false 0)).sum =
      fixed s k := by
  have perm : ∀ {xs ys : List Nat}, xs.Perm ys → xs.sum = ys.sum := by
    intro xs ys hp
    induction hp with
    | nil => rfl
    | cons _ _ ih => simp [ih]
    | swap => simp [Nat.add_left_comm]
    | trans _ _ ih₁ ih₂ => exact ih₁.trans ih₂
  rw [← sum_vectors, ← perm ((table_perm s k).map contribution)]
  suffices ∀ xs : List (List Nat), (∀ gs ∈ xs, gs.length = k+1) →
      (xs.map (score true 0)).sum + (xs.map (score false 0)).sum =
        (xs.map contribution).sum from this _ (fun gs h => ((mem_table gs s k).mp h).1)
  intro xs hc
  induction xs with
  | nil => rfl
  | cons gs xs ih =>
    have hn : gs.length ≠ 1 := by have := hc gs (by simp); omega
    have ht := ih (fun g hg => hc g (.tail _ hg))
    have he : contribution gs = score true 0 gs + score false 0 gs := ite_eq_right hn
    simp only [List.map_cons, List.sum_cons, he]
    omega

/-- V3C51. The index runs from 0 through s inclusive, including s = 0. -/
theorem pairs (s : Nat) :
    table s 1 = (List.range (s+1)).map fun i => [i, s-i] := by
  rw [table_succ]
  generalize List.range (s+1) = is
  induction is with
  | nil => rfl
  | cons i is ih => rw [List.flatMap_cons, ih]; rfl

theorem one_double (s i : Nat) (h : i ≤ s) :
    (marks 0 (paint true (decode [i,s-i]))).sum = 2*s-i ∧
    (marks 0 (paint false (decode [i,s-i]))).sum = s := by
  rw [sum_marks, sum_marks]
  simp [score]
  omega

/-- V3C57. For each a, enumerate b from 0 through s-a. Here s = n-4. -/
theorem triples (s : Nat) :
    table s 2 = (List.range (s+1)).flatMap fun a =>
      (List.range (s-a+1)).map fun b => [a,b,s-a-b] := by
  rw [table_succ]
  simp [pairs, Function.comp_def]

theorem two_doubles (a b c : Nat) :
    (marks 0 (paint true (decode [a,b,c]))).sum = a + 2*b + 2*c ∧
    (marks 0 (paint false (decode [a,b,c]))).sum = a + b + 2*c := by
  rw [sum_marks, sum_marks]
  simp [score]
  omega

/-- V3C63. With three double steps, at most seven units of length and a
    nonempty choice of single steps force length seven and exactly one S. -/
theorem three_doubles (s n : Nat) (h : s + 2*3 = n) (hn : n ≤ 7) :
    0 < s ↔ n = 7 ∧ s = 1 := by omega

theorem three_double_weights (a b c d : Nat) :
    (marks 0 (paint true (decode [a,b,c,d]))).sum = a + 2*b + 2*c + 3*d ∧
    (marks 0 (paint false (decode [a,b,c,d]))).sum = a + b + 2*c + 2*d := by
  rw [sum_marks, sum_marks]
  simp [score]
  omega

/-- V3C64. All-unit words have only one coloring. An all-double word has
    no possible mark. All remaining lengths through seven occur above. -/
theorem exhaustive (s k n : Nat) (h : s + 2*k = n) (hn : n ≤ 7) :
    (k = 0 ∧ fixed s k = n) ∨ (s = 0 ∧ fixed s k = 0) ∨
    (k = 1 ∧ 1 ≤ s ∧ s ≤ 5) ∨ (k = 2 ∧ 1 ≤ s ∧ s ≤ 3) ∨ (k = 3 ∧ s = 1) := by
  by_cases hk : k = 0
  · subst k
    exact Or.inl ⟨rfl, by rw [fixed_zero]; omega⟩
  by_cases hs : s = 0
  · subst s
    have hw := twice_fixed 0 k (by omega)
    simp at hw
    omega
  omega

/-- Contributions by increasing number of double steps. Keep the last
    zero for an all-double word of even positive physical length. -/
def breakdown (n : Nat) : List Nat :=
  n :: (List.range' 1 (n/2)).map fun k =>
    let xs := table (n-2*k) k
    (xs.map (score true 0)).sum + (xs.map (score false 0)).sum

theorem sum_breakdown (n : Nat) : (breakdown n).sum = total n := by
  rw [breakdown, List.sum_cons, by_length]
  congr 1
  apply congrArg List.sum
  apply List.map_congr_left
  intro k hk
  have := List.mem_range'.mp hk
  exact table_total _ _ (by omega)

/-- Doubling before comparison preserves half-integral summands. -/
theorem breakdown_formula (n : Nat) : 2 * (breakdown n).sum = twiceFormula n := by
  rw [sum_breakdown, twice_total]

/- Finite checks of the printed tables. Each row records its actual ordered
   gap vectors through its input and computes the two lists and all sums. -/
private def row (xs : List (List Nat)) : List Nat × List Nat × Nat × Nat × Nat :=
  let red := xs.map (score true 0)
  let blue := xs.map (score false 0)
  (red, blue, red.sum, blue.sum, red.sum + blue.sum)

theorem no_singles :
    table 0 1 = [[0,0]] ∧ row (table 0 1) = ([0],[0],0,0,0) ∧
    table 0 2 = [[0,0,0]] ∧ row (table 0 2) = ([0],[0],0,0,0) ∧
    table 0 3 = [[0,0,0,0]] ∧ row (table 0 3) = ([0],[0],0,0,0) := by decide

theorem V3C52_to_56 :
    row (table 1 1) = ([2,1], [1,1], 3,2,5) ∧
    row (table 2 1) = ([4,3,2], [2,2,2], 9,6,15) ∧
    row (table 3 1) = ([6,5,4,3], [3,3,3,3], 18,12,30) ∧
    row (table 4 1) = ([8,7,6,5,4], [4,4,4,4,4], 30,20,50) ∧
    row (table 5 1) = ([10,9,8,7,6,5], [5,5,5,5,5,5], 45,30,75) := by decide

theorem V3C58_to_59 :
    table 1 2 = [[0,0,1],[0,1,0],[1,0,0]] ∧
    row (table 1 2) = ([2,2,1], [2,1,1], 5,4,9) ∧
    table 2 2 = [[0,0,2],[0,1,1],[0,2,0],[1,0,1],[1,1,0],[2,0,0]] ∧
    row (table 2 2) = ([4,4,4,3,3,2], [4,3,2,3,2,2], 20,16,36) := by decide

theorem V3C60_to_62 :
    table 3 2 =
      [[0,0,3],[0,1,2],[0,2,1],[0,3,0],[1,0,2],
       [1,1,1],[1,2,0],[2,0,1],[2,1,0],[3,0,0]] ∧
    row (table 3 2) = ([6,6,6,6,5,5,5,4,4,3], [6,5,4,3,5,4,3,4,3,3], 50,40,90) :=
  by decide

/-- The final table moves the unique S from left to right. -/
theorem V3C63 :
    (table 1 3).reverse = [[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]] ∧
    row (table 1 3).reverse = ([1,2,2,3], [1,1,2,2], 8,6,14) := by decide

theorem V3C65_to_71 :
    (List.range 8).map breakdown =
      [[0], [1], [2,0], [3,5], [4,15,0], [5,30,9], [6,50,36,0], [7,75,90,14]] ∧
    (breakdown 0).sum = 0 ∧
    (List.range' 1 7).map (fun n => (breakdown n).sum) = [1,2,8,19,44,92,186] := by
  decide

end GapExamples

#print axioms GapExamples.mem_table
#print axioms GapExamples.nodup_table
#print axioms GapExamples.table_perm
#print axioms GapExamples.table_total
#print axioms GapExamples.pairs
#print axioms GapExamples.one_double
#print axioms GapExamples.triples
#print axioms GapExamples.two_doubles
#print axioms GapExamples.three_doubles
#print axioms GapExamples.three_double_weights
#print axioms GapExamples.exhaustive
#print axioms GapExamples.sum_breakdown
#print axioms GapExamples.breakdown_formula
#print axioms GapExamples.no_singles
#print axioms GapExamples.V3C52_to_56
#print axioms GapExamples.V3C58_to_59
#print axioms GapExamples.V3C60_to_62
#print axioms GapExamples.V3C63
#print axioms GapExamples.V3C65_to_71
