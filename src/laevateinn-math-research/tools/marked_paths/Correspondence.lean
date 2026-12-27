import MarkedSeries
import Coefficient

/- Both enumerations use false for S and true for D. A site remembers the
   particular S and the complete prefix and suffix, even for adjacent S's. -/
namespace Correspondence
open MarkedSeries

def prepend (a : Bool) (p : Pair) : Pair := (a :: p.1, p.2)

def sites : W → List Pair
  | [] => []
  | false :: w => ([],w) :: (sites w).map (prepend false)
  | true :: w => (sites w).map (prepend true)

theorem mem_sites (w : W) (p : Pair) : p ∈ sites w ↔ join p = w := by
  obtain ⟨u,v⟩ := p
  induction w generalizing u with
  | nil => cases u <;> simp [sites, join]
  | cons a w ih =>
    cases a <;> cases u <;> simp [sites, prepend, join] at *
    all_goals simp [ih, eq_comm, and_comm]

theorem nodup_sites (w : W) : (sites w).Nodup := by
  induction w with
  | nil => exact List.nodup_nil
  | cons a w ih =>
    have h (b : Bool) : ((sites w).map (prepend b)).Nodup := by
      apply map_nodup ih
      rintro ⟨u,v⟩ ⟨s,t⟩ e
      simpa [prepend] using e
    cases a with
    | false => exact List.nodup_cons.mpr ⟨by simp [prepend], h false⟩
    | true => exact h true

theorem width_distance (w : W) : width w = Paths.distance w := by
  induction w with
  | nil => rfl
  | cons a w ih =>
    change width (a :: w) = Paths.step a + Paths.distance w
    rw [← ih, Nat.add_comm]
    cases a <;> rfl

/-- The two complete lists of marked words differ only in their order. -/
theorem regroup_sites (n : Nat) :
    (marked n).Perm ((Paths.words n).flatMap sites) := by
  have hd : ((Paths.words n).flatMap sites).Nodup := by
    apply flat_nodup (Paths.nodup_words n) (fun w _ => nodup_sites w)
    exact fun u v p hu hv => ((mem_sites u p).mp hu).symm.trans ((mem_sites v p).mp hv)
  apply perm_ext (nodup_marked n) hd
  rintro ⟨u,v⟩
  rw [mem_marked, List.mem_flatMap]
  constructor
  · intro h
    refine ⟨join (u,v), ?_, (mem_sites _ _).mpr rfl⟩
    rw [Paths.mem_words, ← width_distance, width_marked]
    exact h
  · rintro ⟨w,hw,hp⟩
    rw [mem_sites] at hp
    rw [Paths.mem_words, ← hp, ← width_distance, width_marked] at hw
    exact hw

def initial (w : W) : List Bool := if w.count true = 0 then [true] else [true, false]

theorem starts_eq {w : W} {p : Pair} (h : p ∈ sites w) : starts p = initial w := by
  rw [← (mem_sites _ _).mp h]
  simp [starts, onlyS, initial, List.count_eq_zero, join]

/-- Each start is represented once, including the unique coloring with no D. -/
theorem painted (w : W) :
    (initial w).map (fun b => Coeff.paint b w) = Coeff.colorings w := by
  unfold initial Coeff.colorings
  split <;> rfl

theorem painted_sites (w : W) (p : Pair) (h : p ∈ sites w) :
    (starts p).map (fun b => Coeff.paint b w) = Coeff.colorings w := by
  rw [starts_eq h, painted]

/-- Equality of lists in mark order, including repeated weights at distinct sites. -/
theorem marks_by_site (w : W) (b : Bool) (r : Nat) :
    (sites w).map (fun p => 1 + r + redBefore p.1 b) =
      Coeff.marks r (Coeff.paint b w) := by
  induction w generalizing b r with
  | nil => rfl
  | cons a w ih =>
    cases a with
    | false =>
      simp only [sites, List.map_cons, List.map_map, Function.comp_def, prepend, redBefore,
        Coeff.paint, Coeff.marks, Nat.add_zero, ih]
    | true =>
      cases b <;> simp only [sites, List.map_map, Function.comp_def, prepend, redBefore,
        Coeff.paint, Coeff.marks, Bool.not_false, Bool.not_true, Bool.false_eq_true,
        ite_false, ite_true, Nat.zero_add]
      · exact ih true r
      · simp only [← Nat.add_assoc]
        exact ih false (r+1)

private theorem cast_sum (xs : List Nat) :
    (xs.map Int.ofNat).sum = Int.ofNat xs.sum := by
  induction xs with
  | nil => rfl
  | cons x xs ih => rw [List.map_cons, List.sum_cons, ih, List.sum_cons]; rfl

theorem weight_by_site (w : W) (b : Bool) :
    (sites w).map (fun p => weight p b) =
      (Coeff.marks 0 (Coeff.paint b w)).map Int.ofNat := by
  rw [← marks_by_site, List.map_map]
  rfl

private theorem sum_add {α : Type} (xs : List α) (f g : α → Int) :
    (xs.map (fun x => f x + g x)).sum = (xs.map f).sum + (xs.map g).sum := by
  induction xs with
  | nil => rfl
  | cons x xs ih =>
    simp only [List.map_cons, List.sum_cons, ih]
    rw [Int.add_assoc, Int.add_left_comm (g x), ← Int.add_assoc]

private theorem sum_swap (ps : List Pair) (bs : List Bool) :
    (ps.map (fun p => (bs.map (weight p)).sum)).sum =
    (bs.map (fun b => (ps.map (fun p => weight p b)).sum)).sum := by
  induction ps with
  | nil =>
    induction bs with
    | nil => rfl
    | cons b bs ih =>
      rw [List.map_cons, List.sum_cons, ← ih]
      rfl
  | cons p ps ih =>
    simp only [List.map_cons, List.sum_cons, ih]
    exact (sum_add bs (weight p) (fun b => (ps.map (fun p => weight p b)).sum)).symm

/-- Exchange the two finite sums for a fixed word after matching starts and marks. -/
theorem one_word (w : W) :
    ((sites w).map pathTotal).sum = Int.ofNat (Coeff.weight w) := by
  have hs : (sites w).map pathTotal =
      (sites w).map (fun p => ((initial w).map (weight p)).sum) := by
    apply List.map_congr_left
    intro p hp
    rw [pathTotal, starts_eq hp]
  rw [hs, sum_swap, Coeff.weight, ← painted, ← cast_sum]
  simp only [List.map_map, Function.comp_def, weight_by_site, cast_sum]

private theorem perm_sum {xs ys : List Int} (h : xs.Perm ys) : xs.sum = ys.sum := by
  induction h with
  | nil => rfl
  | cons _ _ ih => rw [List.sum_cons, List.sum_cons, ih]
  | swap => simp only [List.sum_cons, Int.add_left_comm]
  | trans _ _ h₁ h₂ => exact h₁.trans h₂

private theorem all_words (ws : List W) :
    ((ws.flatMap sites).map pathTotal).sum = Int.ofNat (ws.map Coeff.weight).sum := by
  induction ws with
  | nil => rfl
  | cons w ws ih =>
    rw [List.flatMap_cons, List.map_append, List.sum_append, one_word, ih, List.map_cons, List.sum_cons]
    rfl

theorem weight_eq (n : Nat) : MarkedSeries.A n = Int.ofNat (MarkedPaths.weightSum n) := by
  rw [MarkedSeries.A, perm_sum ((regroup_sites n).map pathTotal)]
  exact all_words (Paths.words n)

theorem grouped_eq (n : Nat) : MarkedSeries.A n = Int.ofNat (Coeff.total n) := by
  rw [weight_eq, MarkedPaths.weight_eq]

open B01 in
/-- The two main formulas agree at every degree, with k/2 evaluated in Rat. -/
theorem A08_A09 (n : Nat) :
    ((2 * conv x (conv T T) n - conv x (conv U U) n +
        conv x3 (conv T (conv T T)) n : Int) : Rat) =
      (n : Rat) + ((List.range' 1 (n / 2)).map (fun k =>
        (D05.binom (n-k) k : Rat) * ((n-2*k : Nat) : Rat) * (2 + (k : Rat) / 2))).sum := by
  rw [← MarkedSeries.coefficient, weight_eq, Int.ofNat_eq_natCast, Rat.intCast_natCast,
      MarkedPaths.coefficient]

end Correspondence

#print axioms Correspondence.regroup_sites
#print axioms Correspondence.painted_sites
#print axioms Correspondence.marks_by_site
#print axioms Correspondence.weight_by_site
#print axioms Correspondence.one_word
#print axioms Correspondence.weight_eq
#print axioms Correspondence.grouped_eq
#print axioms Correspondence.A08_A09
