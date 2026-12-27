import Weights

/- V3C22–23. A two-element subset specifies two cuts among the s+k
   letters. Its first position receives D and its second receives S.
   Fill all other positions from a word with k-1 double steps. -/
namespace ChoosePositions
open D05 Coeff

/-- A true entry records a selected position, regardless of the letter
    that will occupy it. The three arguments count unselected positions. -/
private def mask (a b c : Nat) : Word :=
  List.replicate a false ++ true :: (List.replicate b false ++ true :: List.replicate c false)

private def cut : Word → Nat × Word
  | [] => (0, [])
  | true :: m => (0, m)
  | false :: m => ((cut m).1 + 1, (cut m).2)

private theorem cut_at (a : Nat) (m : Word) :
    cut (List.replicate a false ++ true :: m) = (a, m) := by
  induction a with
  | zero => rfl
  | succ a ih => simp [List.replicate_succ, cut, ih]

private theorem has_cut (m : Word) (h : 0 < m.count true) :
    ∃ a u, m = List.replicate a false ++ true :: u := by
  induction m with
  | nil => contradiction
  | cons b m ih =>
    cases b with
    | true => exact ⟨0, m, rfl⟩
    | false =>
      obtain ⟨a, u, rfl⟩ := ih (by simpa using h)
      exact ⟨a+1, u, by rw [List.replicate_succ, List.cons_append]⟩

private theorem two_cuts (m : Word) (h : m.count true = 2) : ∃ a b c, m = mask a b c := by
  obtain ⟨a, u, rfl⟩ := has_cut m (by omega)
  simp [List.count_append, List.count_replicate] at h
  obtain ⟨b, v, rfl⟩ := has_cut u (by omega)
  simp [List.count_append, List.count_replicate] at h
  have hv : v = List.replicate v.length false := by
    apply List.eq_replicate_of_mem
    intro d hd
    cases d with
    | false => rfl
    | true => exact False.elim ((List.count_eq_zero.mp (by omega : v.count true = 0)) hd)
  refine ⟨a, b, v.length, ?_⟩
  exact congrArg (fun t => List.replicate a false ++ true :: (List.replicate b false ++ true :: t)) hv

/-- Recover the two independent choices by removing the distinguished letters. -/
private def pack (x : Word × Word × Word) : Word × Word :=
  (mask x.1.length x.2.1.length x.2.2.length, x.1 ++ (x.2.1 ++ x.2.2))

private def place (p : Word × Word) : Word × Word × Word :=
  let a := (cut p.1).1
  let b := (cut (cut p.1).2).1
  (p.2.take a, (p.2.drop a).take b, (p.2.drop a).drop b)

private theorem place_pack (x : Word × Word × Word) : place (pack x) = x := by
  simp [place, pack, mask, cut_at]

private def cartesian (rs : List Word) : List Word → List (Word × Word)
  | [] => []
  | m :: ms => rs.map (Prod.mk m) ++ cartesian rs ms

private theorem cartesian_eq (rs ms : List Word) :
    cartesian rs ms = ms.flatMap (fun m => rs.map (Prod.mk m)) := by
  induction ms with
  | nil => rfl
  | cons m ms ih => rw [cartesian, List.flatMap_cons, ih]

private def choices (s k : Nat) : List (Word × Word) :=
  cartesian (words (s+k-2) (k-1)) (words (s+k) 2)

private theorem mem_choices (s k : Nat) (m r : Word) :
    (m, r) ∈ choices s k ↔ m ∈ words (s+k) 2 ∧ r ∈ words (s+k-2) (k-1) := by
  simp [choices, cartesian_eq]

private theorem pack_place (s k : Nat) (p : Word × Word) (hp : p ∈ choices s k) :
    pack (place p) = p := by
  rcases p with ⟨m, r⟩
  rw [mem_choices, mem_words, mem_words] at hp
  obtain ⟨a, b, c, rfl⟩ := two_cuts m hp.1.2
  have hl := hp.1.1
  simp [mask] at hl
  have ha : (r.take a).length = a := by rw [List.length_take]; omega
  have hb : ((r.drop a).take b).length = b := by rw [List.length_take, List.length_drop]; omega
  have hc : ((r.drop a).drop b).length = c := by rw [List.length_drop, List.length_drop]; omega
  simp only [pack, place, mask, cut_at, ha, hb, hc, List.take_append_drop]

private theorem pack_mem (s k : Nat) (hs : 0 < s) (hk : 0 < k) (x : Word × Word × Word) :
    pack x ∈ choices s k ↔ x.1 ++ true :: (x.2.1 ++ false :: x.2.2) ∈ words (s+k) k := by
  simp [pack, mask, mem_choices, mem_words, List.count_append, List.count_replicate]
  omega

private theorem nodup_choices (s k : Nat) : (choices s k).Nodup := by
  rw [choices, cartesian_eq, List.Nodup, List.pairwise_flatMap]
  constructor
  · intro m _
    exact List.pairwise_map.mpr (List.Pairwise.imp (fun h e => h (Prod.mk.inj e).2)
      (nodup_words (s+k-2) (k-1)))
  · refine List.Pairwise.imp ?_ (nodup_words (s+k) 2)
    intro m n hn x hx y hy he
    obtain ⟨r, _, rfl⟩ := List.mem_map.mp hx
    obtain ⟨t, _, rfl⟩ := List.mem_map.mp hy
    exact hn (Prod.mk.inj he).1

/-- The pieces retain both marked positions even when other letters coincide.
    With either type of step absent there is no ordered pair to mark. -/
def chosen (s k : Nat) : List (Word × Word × Word) :=
  if 0 < s ∧ 0 < k then (choices s k).map place else []

theorem mem_chosen (s k : Nat) (hs : 0 < s) (hk : 0 < k) (x : Word × Word × Word) :
    x ∈ chosen s k ↔ x.1 ++ true :: (x.2.1 ++ false :: x.2.2) ∈ words (s+k) k := by
  rw [chosen, ite_eq_left (show 0 < s ∧ 0 < k from ⟨hs, hk⟩), List.mem_map,
    ← pack_mem s k hs hk]
  constructor
  · rintro ⟨p, hp, rfl⟩
    rw [pack_place s k p hp]
    exact hp
  · intro hx
    exact ⟨pack x, hx, place_pack x⟩

theorem nodup_chosen (s k : Nat) (hs : 0 < s) (hk : 0 < k) : (chosen s k).Nodup := by
  rw [chosen, ite_eq_left (show 0 < s ∧ 0 < k from ⟨hs, hk⟩), List.Nodup, List.pairwise_map]
  refine List.Pairwise.imp_of_mem ?_ (nodup_choices s k)
  intro p q hp hq hn he
  apply hn
  rw [← pack_place s k p hp, ← pack_place s k q hq, he]

theorem length_chosen (s k : Nat) (hs : 0 < s) (hk : 0 < k) :
    (chosen s k).length = binom (s+k) 2 * binom (s+k-2) (k-1) := by
  rw [chosen, ite_eq_left (show 0 < s ∧ 0 < k from ⟨hs, hk⟩), List.length_map,
    choices, cartesian_eq, List.length_flatMap]
  simp only [List.length_map, List.map_const', List.sum_replicate_nat, length_words]

end ChoosePositions

#print axioms ChoosePositions.mem_chosen
#print axioms ChoosePositions.nodup_chosen
#print axioms ChoosePositions.length_chosen
