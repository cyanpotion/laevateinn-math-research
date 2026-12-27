import Triple
import ChoosePositions

/- V3C22–23. The earlier of two selected letters is a red D, the later
   one is an S. The three intervening words may be empty. -/
namespace RestorePositions
open Alternation Triple D05 ChoosePositions

abbrev Cuts := Coeff.Word × Coeff.Word × Coeff.Word

def color (x : Cuts) : Marked := restore ⟨x.1, x.2.1, x.2.2⟩

def unpaint (m : Marked) : Cuts :=
  let t := forget m
  (t.u, t.v, t.w)

theorem unpaint_color (x : Cuts) : unpaint (color x) = x := by
  unfold unpaint color
  rw [forget_restore]

theorem color_unpaint (m : Marked) : color (unpaint m) = m :=
  restore_forget m

/-- Both indices count letters from zero, independently of geometric length.
    The number of preceding double steps forces the starting color. -/
theorem at_positions (u v w : Coeff.Word) :
    let m := color (u,v,w)
    word m = paint (redStart (doubles u)) (u ++ true :: (v ++ false :: w)) ∧
    markR m = u.length ∧ markS m = u.length + 1 + v.length ∧
    letter (word m) u.length = some (some true) ∧
    letter (word m) (u.length + 1 + v.length) = some none := by
  have hr : markR (color (u,v,w)) = u.length := (restored_marks ⟨u,v,w⟩).1
  have hs : markS (color (u,v,w)) = u.length + 1 + v.length := (restored_marks ⟨u,v,w⟩).2
  have h := at_marks (color (u,v,w))
  rw [hr, hs] at h
  exact ⟨restore_word ⟨u,v,w⟩, hr, hs, h⟩

/-- Even if other red or unit steps occur, the given word and two
    positions recover the same three pieces and hence the same object. -/
theorem unique_at_positions (u v w : Coeff.Word) (m : Marked)
    (hw : erase (word m) = u ++ true :: (v ++ false :: w))
    (hr : markR m = u.length) (hs : markS m = u.length + 1 + v.length) :
    m = color (u,v,w) := by
  rw [erase_word, shape] at hw
  rw [← (marks m).1] at hr
  rw [← (marks m).2, hr] at hs
  obtain ⟨hu, htail⟩ := List.append_inj hw hr
  obtain ⟨hv, he⟩ := List.append_inj (List.cons.inj htail).2 (Nat.add_left_cancel hs)
  have hx : unpaint m = (u,v,w) := Prod.ext hu (Prod.ext hv (List.cons.inj he).2)
  rw [← color_unpaint m, hx]

/-- Either zero count precludes a pair, regardless of the enumeration. -/
theorem positive_counts (m : Marked) :
    0 < (erase (word m)).count false ∧ 0 < (erase (word m)).count true := by
  rw [erase_word, shape]
  simp [List.count_append] <;> omega

/-- Restore every entry of the list obtained by first choosing two
    positions and then the other k−1 double steps. -/
def objects (s k : Nat) : List Marked := (chosen s k).map color

theorem mem_objects (s k : Nat) (hs : 0 < s) (hk : 0 < k) (m : Marked) :
    m ∈ objects s k ↔ (erase (word m)).count false = s ∧ (erase (word m)).count true = k := by
  rw [objects, List.mem_map, ← mem_fixed, erase_word]
  have h : unpaint m ∈ chosen s k ↔ shape (forget m) ∈ words (s+k) k :=
    mem_chosen s k hs hk (unpaint m)
  rw [← h]
  constructor
  · rintro ⟨x, hx, rfl⟩
    rwa [unpaint_color]
  · exact fun hx => ⟨unpaint m, hx, color_unpaint m⟩

theorem nodup_objects (s k : Nat) (hs : 0 < s) (hk : 0 < k) : (objects s k).Nodup := by
  have inj : Function.Injective color := by
    intro x y h
    simpa only [unpaint_color] using congrArg unpaint h
  exact List.pairwise_map.mpr (List.Pairwise.imp (fun h e => h (inj e)) (nodup_chosen s k hs hk))

theorem length_objects (s k : Nat) (hs : 0 < s) (hk : 0 < k) :
    (objects s k).length = binom (s+k) 2 * binom (s+k-2) (k-1) := by
  rw [objects, List.length_map, length_chosen s k hs hk]

/-- Include the two empty cases without using k−1 as a count when k = 0. -/
theorem all_counts (s k : Nat) :
    (objects s k).Nodup ∧
    (∀ m, m ∈ objects s k ↔ (erase (word m)).count false = s ∧ (erase (word m)).count true = k) ∧
    (objects s k).length = if 0 < s ∧ 0 < k then binom (s+k) 2 * binom (s+k-2) (k-1) else 0 := by
  by_cases h : 0 < s ∧ 0 < k
  · rw [ite_eq_left h]
    exact ⟨nodup_objects s k h.1 h.2, mem_objects s k h.1 h.2, length_objects s k h.1 h.2⟩
  · have empty : objects s k = [] := by simp [objects, chosen, h]
    rw [empty, ite_eq_right h]
    refine ⟨List.nodup_nil, ?_, rfl⟩
    intro m
    have hp := positive_counts m
    simp only [List.not_mem_nil, false_iff]
    omega

end RestorePositions

#print axioms RestorePositions.unpaint_color
#print axioms RestorePositions.color_unpaint
#print axioms RestorePositions.at_positions
#print axioms RestorePositions.unique_at_positions
#print axioms RestorePositions.positive_counts
#print axioms RestorePositions.mem_objects
#print axioms RestorePositions.nodup_objects
#print axioms RestorePositions.length_objects
#print axioms RestorePositions.all_counts
