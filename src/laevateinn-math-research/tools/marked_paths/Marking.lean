import Paths

/-!
B02, edition 003, lines 17–21 and 59–63. The index is the number of
letters before the mark. A double step occupies one letter index.
-/
namespace Paths

def ValidMark (w : Word) (i : Nat) : Prop := (w.drop i).head? = some S

structure Pointed where
  word : Word
  pos : Nat
  valid : ValidMark word pos

theorem pointed_ext {m m' : Pointed} (hw : m.word = m'.word) (hi : m.pos = m'.pos) :
    m = m' := by
  cases m
  cases m'
  cases hw
  cases hi
  rfl

/-- Every pair is permitted, even two empty words. -/
def stitch (p : Word × Word) : Pointed :=
  ⟨p.1 ++ S :: p.2, p.1.length, by
    unfold ValidMark
    rw [List.drop_left]
    rfl⟩

def cut (m : Pointed) : Word × Word :=
  (m.word.take m.pos, m.word.drop (m.pos + 1))

theorem mark_bound {w : Word} {i : Nat} (h : ValidMark w i) : i < w.length := by
  apply Nat.lt_of_not_ge
  intro hle
  unfold ValidMark at h
  rw [List.drop_eq_nil_iff.mpr hle] at h
  exact nomatch h

theorem mark_drop {w : Word} {i : Nat} (h : ValidMark w i) :
    w.drop i = S :: w.drop (i + 1) := by
  unfold ValidMark at h
  rw [← List.drop_drop]
  cases he : w.drop i with
  | nil =>
    rw [he] at h
    exact nomatch h
  | cons a v =>
    rw [he, List.head?_cons] at h
    rw [Option.some.inj h]
    rfl

theorem cut_stitch (p : Word × Word) : cut (stitch p) = p := by
  change ((p.1 ++ S :: p.2).take p.1.length,
          (p.1 ++ S :: p.2).drop (p.1.length + 1)) = p
  rw [List.take_left, ← List.drop_drop, List.drop_left]
  rfl

theorem stitch_cut (m : Pointed) : stitch (cut m) = m := by
  apply pointed_ext
  · change m.word.take m.pos ++ S :: m.word.drop (m.pos+1) = m.word
    rw [← mark_drop m.valid, List.take_append_drop]
  · exact List.length_take_of_le (Nat.le_of_lt (mark_bound m.valid))

theorem stitch_injective : Function.Injective stitch := by
  intro p q h
  exact (cut_stitch p).symm.trans ((congrArg cut h).trans (cut_stitch q))

theorem stitch_distance (p : Word × Word) :
    distance (stitch p).word = distance p.1 + 1 + distance p.2 := by
  change distance (p.1 ++ S :: p.2) = _
  rw [distance_append, Nat.add_assoc]
  rfl

theorem stitch_counts (p : Word × Word) :
    (stitch p).word.count S = p.1.count S + 1 + p.2.count S ∧
    (stitch p).word.count D = p.1.count D + p.2.count D := by
  unfold stitch
  rw [List.count_append, List.count_append, List.count_cons_self,
      List.count_cons_of_ne (by decide : S ≠ D), Nat.add_assoc, Nat.add_comm 1]
  exact ⟨rfl, rfl⟩

theorem B02 (m : Pointed) :
    ∃ p : Word × Word, stitch p = m ∧ (∀ q, stitch q = m → q = p) ∧
      m.pos = p.1.length ∧ distance m.word = distance p.1 + 1 + distance p.2 := by
  refine ⟨cut m, stitch_cut m, fun _ h => stitch_injective (h.trans (stitch_cut m).symm),
          ?_, ?_⟩
  · exact (congrArg Pointed.pos (stitch_cut m)).symm
  · exact (congrArg (fun a => distance a.word) (stitch_cut m)).symm.trans
      (stitch_distance (cut m))

/-- The two lengths can be constrained independently, as in the product xT². -/
theorem B02_fixed (n : Nat) (p : Word × Word) :
    (stitch p).word ∈ words n ↔ distance p.1 + 1 + distance p.2 = n := by
  rw [mem_words, stitch_distance]

def positions : Word → List Nat
  | [] => []
  | false :: w => 0 :: (positions w).map Nat.succ
  | true :: w => (positions w).map Nat.succ

private theorem no_zero (xs : List Nat) : 0 ∉ xs.map Nat.succ := by
  intro h
  obtain ⟨i, _, hi⟩ := map_mem.mp h
  exact Nat.succ_ne_zero i hi

private theorem pos_succ (a : Bool) (w : Word) (i : Nat) :
    i + 1 ∈ positions (a :: w) ↔ i ∈ positions w := by
  have e : i + 1 ∈ (positions w).map Nat.succ ↔ i ∈ positions w := by
    constructor
    · intro h
      obtain ⟨j, hj, he⟩ := map_mem.mp h
      exact Nat.succ.inj he ▸ hj
    · exact fun hi => map_mem.mpr ⟨i, hi, rfl⟩
  cases a with
  | false =>
    rw [positions, List.mem_cons]
    exact ⟨fun h => h.elim (fun h => nomatch h) e.mp, fun hi => .inr (e.mpr hi)⟩
  | true => exact e

theorem mem_positions (w : Word) (i : Nat) : i ∈ positions w ↔ ValidMark w i := by
  induction w generalizing i with
  | nil =>
    unfold ValidMark
    rw [List.drop_nil]
    exact ⟨(fun h => nomatch h), (fun h => nomatch h)⟩
  | cons a w ih =>
    cases i with
    | zero =>
      cases a with
      | false => exact ⟨fun _ => rfl, fun _ => .head _⟩
      | true =>
        exact ⟨fun h => False.elim (no_zero _ h), (fun h => nomatch h)⟩
    | succ i =>
      rw [pos_succ, ih]
      exact Iff.rfl

theorem nodup_positions (w : Word) : (positions w).Nodup := by
  induction w with
  | nil => exact .nil
  | cons a w ih =>
    have h := map_unique (f := Nat.succ) (fun _ _ e => Nat.succ.inj e) ih
    cases a
    · exact List.nodup_cons.mpr ⟨no_zero _, h⟩
    · exact h

theorem length_positions (w : Word) : (positions w).length = w.count S := by
  induction w with
  | nil => rfl
  | cons a w ih =>
    cases a
    · rw [positions, List.length_cons, List.length_map, ih, List.count_cons_self]
    · rw [positions, List.length_map, ih, List.count_cons_of_ne (by decide : D ≠ S)]

theorem B02_positions (w : Word) :
    (positions w).Nodup ∧ (∀ i, i ∈ positions w ↔ ValidMark w i) ∧
    (positions w).length = w.count S :=
  ⟨nodup_positions w, mem_positions w, length_positions w⟩

theorem B02_repeated :
    positions [S, S] = [0, 1] ∧
    (stitch ([], [S])).word = (stitch ([S], [])).word ∧
    stitch ([], [S]) ≠ stitch ([S], []) := by
  refine ⟨rfl, rfl, ?_⟩
  intro h
  have impossible : 0 = 1 := congrArg Pointed.pos h
  exact nomatch impossible

#print axioms mark_bound
#print axioms mark_drop
#print axioms cut_stitch
#print axioms stitch_cut
#print axioms stitch_injective
#print axioms stitch_distance
#print axioms stitch_counts
#print axioms B02
#print axioms B02_fixed
#print axioms mem_positions
#print axioms nodup_positions
#print axioms length_positions
#print axioms B02_positions
#print axioms B02_repeated

end Paths
