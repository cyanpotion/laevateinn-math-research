import Sum

/- v003, lines 31–49 and 155–161. Uncolored S = false, D = true.
   Colored S = none, R = some true, B = some false. -/
namespace Coeff
open D05

abbrev Word := List Bool
abbrev Colored := List (Option Bool)

def erase (c : Colored) : Word := c.map Option.isSome

def paint (b : Bool) : Word → Colored
  | [] => []
  | false :: w => none :: paint b w
  | true :: w => some b :: paint (!b) w

/-- Applied to the double-step subsequence only. -/
def alternating : List Bool → Prop
  | [] => True
  | [_] => True
  | a :: b :: t => a ≠ b ∧ alternating (b :: t)

def colorings (w : Word) : List Colored :=
  if w.count true = 0 then [paint true w] else [paint true w, paint false w]

private theorem empty_colors (w : Word) (b : Bool) (h : w.count true = 0) :
    paint b w = paint true w := by
  induction w with
  | nil => rfl
  | cons a t ih =>
    cases a with
    | false => simp [paint, ih (by simpa using h)]
    | true => simp at h

private theorem colors_differ (w : Word) (h : w.count true ≠ 0) :
    paint true w ≠ paint false w := by
  induction w with
  | nil => simp at h
  | cons a t ih =>
    cases a with
    | false => simp [paint, ih (by simpa using h)]
    | true => simp [paint]

theorem nodup_colorings (w : Word) : (colorings w).Nodup := by
  unfold colorings
  split
  · simp
  · next h => simp [colors_differ w h]

private theorem paint_valid (w : Word) (b : Bool) :
    erase (paint b w) = w ∧ alternating ((paint b w).filterMap id) ∧
      (∀ a t, (paint b w).filterMap id = a :: t → a = b) := by
  induction w generalizing b with
  | nil => simp [erase, paint, alternating]
  | cons a w ih =>
    cases a with
    | false => simpa [erase, paint] using ih b
    | true =>
      obtain ⟨hw, ha, hd⟩ := ih (!b)
      simp only [erase] at hw
      simp [paint, erase, hw]
      cases he : (paint (!b) w).filterMap id with
      | nil => simp [alternating]
      | cons d ds =>
        have ed := hd d ds he
        rw [he] at ha
        exact ⟨by rw [ed]; cases b <;> decide, ha⟩

private theorem paint_complete (c : Colored) (b : Bool) (ha : alternating (c.filterMap id))
    (hb : ∀ a t, c.filterMap id = a :: t → a = b) : paint b (erase c) = c := by
  induction c generalizing b with
  | nil => rfl
  | cons a c ih =>
    cases a with
    | none => exact congrArg (List.cons none) (ih b ha hb)
    | some d =>
      have eq : d = b := hb d _ rfl
      subst d
      change alternating (b :: c.filterMap id) at ha
      apply congrArg (List.cons (some b))
      apply ih (!b)
      · cases he : c.filterMap id with
        | nil => trivial
        | cons d ds =>
          rw [he] at ha
          exact ha.2
      · intro d ds he
        rw [he] at ha
        have hn : b ≠ d := ha.1
        cases b <;> cases d <;> first | rfl | contradiction

theorem mem_colorings (c : Colored) (w : Word) :
    c ∈ colorings w ↔ erase c = w ∧ alternating (c.filterMap id) := by
  have hm : c ∈ colorings w ↔ ∃ b, paint b w = c := by
    unfold colorings
    split
    · next h =>
      simp [empty_colors w _ h, eq_comm]
    · simp [eq_comm, or_comm]
  rw [hm]
  constructor
  · rintro ⟨b, rfl⟩
    exact ⟨(paint_valid w b).1, (paint_valid w b).2.1⟩
  · rintro ⟨rfl, ha⟩
    cases he : c.filterMap id with
    | nil => exact ⟨true, paint_complete c true ha (by simp [he])⟩
    | cons d ds => exact ⟨d, paint_complete c d ha (by simp [he])⟩

/-- One entry per occurrence of S, in order. r counts earlier red steps. -/
def marks (r : Nat) : Colored → List Nat
  | [] => []
  | none :: c => (1+r) :: marks r c
  | some true :: c => marks (r+1) c
  | some false :: c => marks r c

theorem length_marks (c : Colored) (r : Nat) :
    (marks r c).length = (erase c).count false := by
  induction c generalizing r with
  | nil => rfl
  | cons a c ih =>
    unfold erase at *
    cases a with
    | none => simp [marks, ih]
    | some b => cases b <;> simp [marks, ih]

theorem mark_at (u v : Colored) (r : Nat) :
    (marks r (u ++ none :: v))[u.count none]? =
      some (1 + r + u.count (some true)) := by
  induction u generalizing r with
  | nil => rfl
  | cons a u ih =>
    cases a with
    | none => simp [marks, ih]
    | some b => cases b <;> simp [marks, ih] <;> omega

/-- At each S, record the number of earlier D steps plus an initial offset. -/
def earlier (j : Nat) : Word → List Nat
  | [] => []
  | false :: w => j :: earlier j w
  | true :: w => earlier (j+1) w

theorem earlier_at (u v : Word) (j : Nat) :
    (earlier j (u ++ false :: v))[u.count false]? = some (j + u.count true) := by
  induction u generalizing j with
  | nil => rfl
  | cons a u ih => cases a <;> simp [earlier, ih] <;> omega

/-- The two readings use the same mark, never independent colors at the cut. -/
theorem D03 (w : Word) (b : Bool) (r q : Nat) :
    List.zipWith (· + ·) (marks r (paint b w)) (marks q (paint (!b) w)) =
      earlier (2+r+q) w := by
  induction w generalizing b r q with
  | nil => rfl
  | cons a w ih =>
    cases a with
    | false => simp [paint, marks, earlier, ih]; omega
    | true =>
      cases b
      · simpa [paint, marks, earlier, Nat.add_assoc] using ih true r (q+1)
      · simpa [paint, marks, earlier, Nat.add_assoc, Nat.add_comm, Nat.add_left_comm]
          using ih false (r+1) q

theorem D04 (w : Word) (j : Nat) :
    (earlier j w).sum = j * w.count false + inversions w := by
  induction w generalizing j with
  | nil => simp [earlier, inversions]
  | cons a w ih =>
    cases a <;> simp [earlier, inversions, ih, Nat.mul_succ, Nat.succ_mul] <;> omega

private theorem zip_sum (xs ys : List Nat) (h : xs.length = ys.length) :
    (List.zipWith (· + ·) xs ys).sum = xs.sum + ys.sum := by
  induction xs generalizing ys with
  | nil => cases ys <;> simp_all
  | cons x xs ih =>
    cases ys with
    | nil => simp at h
    | cons y ys =>
      simp only [List.zipWith_cons_cons, List.sum_cons, ih ys (by simpa using h)]
      omega

theorem two_starts (w : Word) :
    (marks 0 (paint true w)).sum + (marks 0 (paint false w)).sum =
      2 * w.count false + inversions w := by
  have hl : (marks 0 (paint true w)).length = (marks 0 (paint false w)).length := by
    rw [length_marks, length_marks, (paint_valid w true).1, (paint_valid w false).1]
  rw [← zip_sum _ _ hl]
  exact (D03 w true 0 0 ▸ D04 w 2)

/-- The coefficient is computed from actual colorings and all their mark positions. -/
def weight (w : Word) : Nat :=
  ((colorings w).map (fun c => (marks 0 c).sum)).sum

theorem weight_pos (w : Word) (h : 0 < w.count true) :
    weight w = 2 * w.count false + inversions w := by
  simpa [weight, colorings, Nat.ne_of_gt h] using two_starts w

theorem weight_zero (w : Word) (h : w.count true = 0) : weight w = w.count false := by
  have hm : (marks 0 (paint true w)).sum = w.count false := by
    induction w with
    | nil => rfl
    | cons a w ih =>
      cases a with
      | true => simp at h
      | false => simp [paint, marks, ih (by simpa using h), Nat.add_comm]
  simp [weight, colorings, h, hm]

def fixed (s k : Nat) : Nat := ((words (s+k) k).map weight).sum

private theorem sum_pos (s k : Nat) (hk : 0 < k) (ws : List Word)
    (hc : ∀ w ∈ ws, w.count false = s ∧ w.count true = k) :
    (ws.map weight).sum = 2 * s * ws.length + (ws.map inversions).sum := by
  induction ws with
  | nil => simp
  | cons w ws ih =>
    obtain ⟨hs, hd⟩ := hc w (by simp)
    have ht := ih (fun x hx => hc x (.tail _ hx))
    rw [List.map_cons, List.sum_cons, weight_pos w (by omega), hs, ht, List.length_cons,
      Nat.mul_succ, List.map_cons, List.sum_cons]
    omega

theorem fixed_zero (s : Nat) : fixed s 0 = s := by
  have hs : ∀ ws : List Word, (∀ w ∈ ws, w.count false = s ∧ w.count true = 0) →
      (ws.map weight).sum = s * ws.length := by
    intro ws hc
    induction ws with
    | nil => simp
    | cons w ws ih =>
      obtain ⟨hw, hd⟩ := hc w (by simp)
      rw [List.map_cons, List.sum_cons, weight_zero w hd, hw, ih (fun x hx => hc x (.tail _ hx)),
        List.length_cons, Nat.mul_succ, Nat.add_comm]
  unfold fixed
  rw [hs _ (fun w => (mem_fixed w s 0).mp), length_words, binom, Nat.mul_one]

theorem twice_fixed (s k : Nat) (hk : 0 < k) :
    2 * fixed s k = (4+k) * s * binom (s+k) k := by
  unfold fixed
  rw [sum_pos s k hk _ (fun w => (mem_fixed w s k).mp), length_words,
    Nat.mul_add, twice_sum, Nat.add_mul, Nat.add_mul, Nat.mul_comm k s,
    ← Nat.mul_assoc, ← Nat.mul_assoc]

theorem fixed_rat (s k : Nat) (hk : 0 < k) :
    (fixed s k : Rat) = (binom (s+k) k : Rat) * s * (2 + (k : Rat) / 2) := by
  have h := congrArg (fun i : Nat => (i : Rat)) (twice_fixed s k hk)
  simp only [Rat.natCast_mul, Rat.natCast_add, Rat.natCast_ofNat] at h
  calc
    (fixed s k : Rat) = ((fixed s k : Rat) * 2) / 2 :=
      (Rat.mul_div_cancel (by decide)).symm
    _ = (binom (s+k) k : Rat) * s * (2 + (k : Rat) / 2) := by
      rw [Rat.mul_comm _ 2, h, Rat.mul_comm _ (binom (s+k) k : Rat),
        Rat.mul_comm (4 + (k : Rat)), ← Rat.mul_assoc, Rat.div_def, Rat.mul_assoc,
        Rat.add_mul, ← Rat.div_def, ← Rat.div_def]
      have four : (4 : Rat) = 2 * 2 := (Rat.natCast_mul 2 2)
      rw [four, Rat.mul_div_cancel (by decide)]

private def buckets (n : Nat) : List Nat → List Word
  | [] => []
  | k :: ks => words (n-k) k ++ buckets n ks

private theorem buckets_eq (n : Nat) (ks : List Nat) :
    buckets n ks = ks.flatMap (fun k => words (n-k) k) := by
  induction ks with
  | nil => rfl
  | cons k ks ih => rw [buckets, ih, List.flatMap_cons]

/-- Enumerate by number of double steps. The resulting lists will be proved
    disjoint and exhaustive for the physical length n. -/
def paths (n : Nat) : List Word :=
  buckets n (List.range (n / 2 + 1))

theorem mem_paths (n : Nat) (w : Word) :
    w ∈ paths n ↔ w.count false + 2 * w.count true = n := by
  simp only [paths, buckets_eq, List.mem_flatMap, List.mem_range, mem_words, ← counts w]
  constructor
  · rintro ⟨k, hb, hl, hk⟩
    omega
  · intro h
    exact ⟨w.count true, by omega, by omega, rfl⟩

theorem nodup_paths (n : Nat) : (paths n).Nodup := by
  rw [paths, buckets_eq]
  suffices ∀ ks : List Nat, ks.Nodup →
      (ks.flatMap (fun k => words (n-k) k)).Nodup from this _ List.nodup_range
  intro ks hk
  induction ks with
  | nil => simp
  | cons k ks ih =>
    obtain ⟨hn, ht⟩ := List.nodup_cons.mp hk
    rw [List.flatMap_cons, List.nodup_append]
    refine ⟨nodup_words (n-k) k, ih ht, ?_⟩
    rintro w hw v hv rfl
    obtain ⟨j, hj, hv⟩ := List.mem_flatMap.mp hv
    have eq : k = j := ((mem_words w _ _).mp hw).2.symm.trans ((mem_words w _ _).mp hv).2
    exact hn (eq ▸ hj)

def total (n : Nat) : Nat := ((paths n).map weight).sum

private theorem by_count (n : Nat) (ks : List Nat) :
    ((ks.flatMap (fun k => words (n-k) k)).map weight).sum =
      (ks.map (fun k => ((words (n-k) k).map weight).sum)).sum := by
  induction ks with
  | nil => rfl
  | cons k ks ih =>
    rw [List.flatMap_cons, List.map_append, List.sum_append, ih, List.map_cons, List.sum_cons]

theorem by_length (n : Nat) :
    total n = n + ((List.range' 1 (n / 2)).map (fun k => fixed (n-2*k) k)).sum := by
  unfold total paths
  rw [buckets_eq, by_count, List.range_succ_eq_map, List.map_cons, List.sum_cons]
  congr 1
  · exact fixed_zero n
  · have h : List.range' 1 (n / 2) = (List.range (n / 2)).map Nat.succ := by
      rw [List.range'_eq_map_range]
      apply List.map_congr_left
      intro x _
      omega
    rw [← h]
    apply congrArg List.sum
    apply List.map_congr_left
    intro k hk
    have hb := List.mem_range'.mp hk
    unfold fixed
    rw [show n - 2*k + k = n - k by omega]

theorem total_zero : total 0 = 0 := by
  rw [by_length]
  rfl

private theorem cast_sum (ks : List Nat) (f : Nat → Nat) :
    ((ks.map f).sum : Rat) = (ks.map (fun k => (f k : Rat))).sum := by
  induction ks with
  | nil => rfl
  | cons k ks ih =>
    rw [List.map_cons, List.sum_cons, Rat.natCast_add, ih, List.map_cons, List.sum_cons]

/-- A09, v003 line 47. The upper bound is inclusive and all arithmetic
    involving k/2 is rational. The cast of n-2*k is after subtraction in Nat. -/
theorem A09 (n : Nat) :
    (total n : Rat) = (n : Rat) + ((List.range' 1 (n / 2)).map (fun k =>
      (binom (n-k) k : Rat) * ((n-2*k : Nat) : Rat) * (2 + (k : Rat) / 2))).sum := by
  rw [by_length, Rat.natCast_add, cast_sum]
  apply congrArg ((n : Rat) + ·)
  apply congrArg List.sum
  apply List.map_congr_left
  intro k hk
  have hb := List.mem_range'.mp hk
  rw [fixed_rat _ _ (by omega), show n-2*k+k = n-k by omega]


/-- Numerical checks at lines 181–209, in the order of the paper.
    The first two tables start with D. The third moves S from left to right. -/
private def row (s k : Nat) (reverse : Bool) : List Nat × List Nat × Nat × Nat × Nat :=
  let ws := words (s+k) k
  let order := if reverse then ws.reverse else ws
  let red := order.map (fun w => (marks 0 (paint true w)).sum)
  let blue := order.map (fun w => (marks 0 (paint false w)).sum)
  (red, blue, red.sum, blue.sum, fixed s k)

theorem E06_to_E10 :
    row 1 1 true = ([2,1], [1,1], 3,2,5) ∧
    row 2 1 true = ([4,3,2], [2,2,2], 9,6,15) ∧
    row 3 1 true = ([6,5,4,3], [3,3,3,3], 18,12,30) ∧
    row 4 1 true = ([8,7,6,5,4], [4,4,4,4,4], 30,20,50) ∧
    row 5 1 true = ([10,9,8,7,6,5], [5,5,5,5,5,5], 45,30,75) := by decide

theorem E11_to_E14 :
    row 1 2 true = ([2,2,1], [2,1,1], 5,4,9) ∧
    row 2 2 true = ([4,4,4,3,3,2], [4,3,2,3,2,2], 20,16,36) ∧
    row 3 2 true = ([6,6,6,6,5,5,5,4,4,3], [6,5,4,3,5,4,3,4,3,3], 50,40,90) ∧
    row 1 3 false = ([1,2,2,3], [1,1,2,2], 8,6,14) := by decide

theorem E15_to_E20 : (List.range 8).map total = [0, 1, 2, 8, 19, 44, 92, 186] := by
  decide

/-- Double before evaluation so that the half-integral factor is exact. -/
def twiceFormula (n : Nat) : Nat :=
  2*n + ((List.range' 1 (n/2)).map (fun k => (4+k)*(n-2*k)*binom (n-k) k)).sum

theorem twice_total (n : Nat) : 2 * total n = twiceFormula n := by
  have hs : ∀ xs : List Nat, ∀ f : Nat → Nat,
      2 * (xs.map f).sum = (xs.map (fun x => 2 * f x)).sum := by
    intro xs f
    induction xs with
    | nil => rfl
    | cons x xs ih =>
      rw [List.map_cons, List.sum_cons, Nat.mul_add, ih, List.map_cons, List.sum_cons]
  rw [by_length, Nat.mul_add, hs, twiceFormula]
  apply congrArg (2*n + ·)
  apply congrArg List.sum
  apply List.map_congr_left
  intro k hk
  have hb := List.mem_range'.mp hk
  rw [twice_fixed _ _ (by omega), show n-2*k+k = n-k by omega]

theorem E21 :
    (List.range' 1 7).map twiceFormula = [2*1, 2*2, 2*8, 2*19, 2*44, 2*92, 2*186] := by
  decide

end Coeff

#print axioms Coeff.nodup_colorings
#print axioms Coeff.mem_colorings
#print axioms Coeff.length_marks
#print axioms Coeff.mark_at
#print axioms Coeff.earlier_at
#print axioms Coeff.D03
#print axioms Coeff.D04
#print axioms Coeff.two_starts
#print axioms Coeff.weight_pos
#print axioms Coeff.weight_zero
#print axioms Coeff.fixed_zero
#print axioms Coeff.twice_fixed
#print axioms Coeff.fixed_rat
#print axioms Coeff.mem_paths
#print axioms Coeff.nodup_paths
#print axioms Coeff.by_length
#print axioms Coeff.total_zero
#print axioms Coeff.A09
#print axioms Coeff.E06_to_E10
#print axioms Coeff.E11_to_E14
#print axioms Coeff.E15_to_E20
#print axioms Coeff.twice_total
#print axioms Coeff.E21
