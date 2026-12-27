import Alternation

/- Lean 4.37.1. A marked R is earlier than a marked S.
   The cuts are data: the same letter elsewhere does not carry the mark. -/
namespace Triple
open Alternation

structure Pieces where
  u : Shape
  v : Shape
  w : Shape

def join (a b c : Path) : Path := a ++ some true :: (b ++ none :: c)

structure Marked where
  a : Path
  b : Path
  c : Path
  alt : Alternates (colors (join a b c))

def word (m : Marked) := join m.a m.b m.c
def forget (m : Marked) : Pieces := ⟨erase m.a, erase m.b, erase m.c⟩
def shape (t : Pieces) : Shape := t.u ++ true :: (t.v ++ false :: t.w)
def first (t : Pieces) : Bool := redStart (doubles t.u)

/-- Color needed at the next D after painting the entire prefix. -/
def next (b : Bool) : Shape → Bool
  | [] => b
  | false :: s => next b s
  | true :: s => next (!b) s

theorem paint_append (s t : Shape) (b : Bool) :
    paint b (s ++ t) = paint b s ++ paint (next b s) t := by
  induction s generalizing b with
  | nil => rfl
  | cons x s ih =>
    cases x with
    | false => exact congrArg (List.cons none) (ih b)
    | true => exact congrArg (List.cons (some b)) (ih (!b))

theorem next_red (s : Shape) : next (redStart (doubles s)) s = true := by
  induction s with
  | nil => rfl
  | cons x s ih =>
    cases x with
    | false => exact ih
    | true =>
      change next (!!(redStart (doubles s))) s = true
      rw [Bool.not_not]
      exact ih

theorem join_paint (t : Pieces) :
    join (paint (first t) t.u) (paint false t.v) (paint (next false t.v) t.w) =
    paint (first t) (shape t) := by
  unfold shape first
  rw [paint_append, next_red]
  change _ = paint (redStart (doubles t.u)) t.u ++ some true ::
    paint false (t.v ++ false :: t.w)
  rw [paint_append t.v]
  rfl

/-- Paint U with the forced first color. The next D after the red marker
    must be blue. The S marker does not change the color expected in W. -/
def restore (t : Pieces) : Marked :=
  ⟨paint (first t) t.u, paint false t.v, paint (next false t.v) t.w, by
    rw [join_paint]
    exact (paint_valid _ _).2⟩

theorem restore_word (t : Pieces) :
    word (restore t) = paint (first t) (shape t) := join_paint t

theorem forget_restore (t : Pieces) : forget (restore t) = t := by
  change Pieces.mk (erase (paint (first t) t.u)) (erase (paint false t.v))
    (erase (paint (next false t.v) t.w)) = t
  rw [(paint_spec t.u _).1, (paint_spec t.v _).1, (paint_spec t.w _).1]

theorem erase_append (a b : Path) : erase (a ++ b) = erase a ++ erase b := by
  induction a with
  | nil => rfl
  | cons x a ih => exact congrArg (List.cons x.isSome) ih

theorem erase_word (m : Marked) : erase (word m) = shape (forget m) := by
  unfold word join
  rw [erase_append]
  change erase m.a ++ true :: erase (m.b ++ none :: m.c) = _
  rw [erase_append]
  rfl

theorem forced (m : Marked) :
    word m = paint (first (forget m)) (shape (forget m)) := by
  apply (split_red_iff (erase m.a) (erase m.b ++ false :: erase m.c) (word m)).1
  refine ⟨⟨erase_word m, m.alt⟩, m.a, m.b ++ none :: m.c, rfl, rfl, ?_⟩
  exact erase_append m.b (none :: m.c)

theorem unique_first (m : Marked) :
    Unique fun b => word m = paint b (shape (forget m)) := by
  refine ⟨first (forget m), forced m, ?_⟩
  intro b h
  have pos : 0 < doubles (shape (forget m)) :=
    Nat.lt_of_le_of_lt (Nat.zero_le _) (split_index_bound _ _)
  have e := congrArg colors (h.symm.trans (forced m))
  rw [(paint_spec _ b).2, (paint_spec _ (first (forget m))).2] at e
  exact run_injective pos e

/- Zero-based letter indices in the colored word, counting S as one letter. -/
def markR (m : Marked) := m.a.length
def markS (m : Marked) := m.a.length + 1 + m.b.length

theorem ordered (m : Marked) : markR m < markS m :=
  Nat.le_add_right (m.a.length + 1) m.b.length

theorem erase_length (a : Path) : (erase a).length = a.length := by
  induction a with
  | nil => rfl
  | cons x a ih => exact congrArg Nat.succ ih

theorem marks (m : Marked) :
    (forget m).u.length = markR m ∧
    (forget m).u.length + 1 + (forget m).v.length = markS m := by
  refine ⟨erase_length m.a, ?_⟩
  change (erase m.a).length + 1 + (erase m.b).length =
    m.a.length + 1 + m.b.length
  rw [erase_length, erase_length]

theorem cut_eq {a a' d d' : Path} (hw : a ++ d = a' ++ d')
    (hl : a.length = a'.length) : a = a' ∧ d = d' := by
  induction a generalizing a' with
  | nil =>
    cases a' with
    | nil => exact ⟨rfl, hw⟩
    | cons y a' => cases hl
  | cons x a ih =>
    cases a' with
    | nil => cases hl
    | cons y a' =>
      have eq : x = y ∧ a ++ d = a' ++ d' := List.cons.inj hw
      obtain ⟨ha, hd⟩ := ih eq.2 (Nat.succ.inj hl)
      rw [eq.1, ha]
      exact ⟨rfl, hd⟩

theorem cancel_left {i j k : Nat} (h : i + j = i + k) : j = k := by
  induction i with
  | zero =>
    rw [Nat.zero_add, Nat.zero_add] at h
    exact h
  | succ i ih =>
    rw [Nat.succ_add, Nat.succ_add] at h
    exact ih (Nat.succ.inj h)

/-- Equality of the unmarked words alone would lose the two cuts. -/
theorem marked_ext {m n : Marked} (hw : word m = word n)
    (hr : markR m = markR n) (hs : markS m = markS n) : m = n := by
  cases m with
  | mk a b c alt =>
    cases n with
    | mk a' b' c' alt' =>
      change a.length = a'.length at hr
      change a.length + 1 + b.length = a'.length + 1 + b'.length at hs
      rw [hr] at hs
      have hb := cancel_left hs
      change join a b c = join a' b' c' at hw
      unfold join at hw
      obtain ⟨ea, e⟩ := cut_eq hw hr
      obtain ⟨eb, ec⟩ := cut_eq (List.cons.inj e).2 hb
      have ec' : c = c' := (List.cons.inj ec).2
      subst a'
      subst b'
      subst c'
      rfl

theorem restore_forget (m : Marked) : restore (forget m) = m := by
  apply marked_ext
  · exact (restore_word (forget m)).trans (forced m).symm
  · rw [← (marks _).1, ← (marks m).1, forget_restore]
  · rw [← (marks _).2, ← (marks m).2, forget_restore]

theorem bijection :
    (∀ m, restore (forget m) = m) ∧ (∀ t, forget (restore t) = t) :=
  ⟨restore_forget, forget_restore⟩

theorem unique_restore (t : Pieces) : Unique fun m => forget m = t := by
  refine ⟨restore t, forget_restore t, ?_⟩
  intro m h
  exact (restore_forget m).symm.trans (congrArg restore h)

/-- Outer none means out of bounds. Outer some with inner none is an S. -/
def letter : Path → Nat → Option (Option Bool)
  | [], _ => none
  | x :: _, 0 => some x
  | _ :: xs, i + 1 => letter xs i

theorem letter_append (a d : Path) (i : Nat) :
    letter (a ++ d) (a.length + i) = letter d i := by
  induction a with
  | nil =>
    rw [List.length_nil, Nat.zero_add]
    rfl
  | cons x a ih =>
    rw [List.length_cons, Nat.succ_add]
    exact ih

theorem at_marks (m : Marked) :
    letter (word m) (markR m) = some (some true) ∧
    letter (word m) (markS m) = some none := by
  unfold word join markR markS
  constructor
  · exact letter_append m.a (some true :: (m.b ++ none :: m.c)) 0
  · rw [Nat.add_assoc, letter_append, Nat.add_comm 1]
    exact letter_append m.b (none :: m.c) 0

theorem restored_marks (t : Pieces) :
    markR (restore t) = t.u.length ∧
    markS (restore t) = t.u.length + 1 + t.v.length := by
  have h := marks (restore t)
  rw [forget_restore] at h
  exact ⟨h.1.symm, h.2.symm⟩

/-- Additive weights d for D and s for S. -/
def weight (d s : Nat) : Shape → Nat
  | [] => 0
  | false :: u => s + weight d s u
  | true :: u => d + weight d s u

theorem weight_append (d s : Nat) (u v : Shape) :
    weight d s (u ++ v) = weight d s u + weight d s v := by
  induction u with
  | nil => exact (Nat.zero_add _).symm
  | cons x u ih =>
    cases x with
    | false => exact (congrArg (Nat.add s) ih).trans (Nat.add_assoc _ _ _).symm
    | true => exact (congrArg (Nat.add d) ih).trans (Nat.add_assoc _ _ _).symm

theorem weight_shape (d s : Nat) (t : Pieces) :
    weight d s (shape t) =
    (d+s) + (weight d s t.u + (weight d s t.v + weight d s t.w)) := by
  unfold shape
  rw [weight_append]
  change weight d s t.u + (d + weight d s (t.v ++ false :: t.w)) = _
  rw [weight_append]
  change weight d s t.u + (d + (weight d s t.v + (s + weight d s t.w))) = _
  rw [Nat.add_left_comm (weight d s t.v) s, Nat.add_left_comm (weight d s t.u) d,
    Nat.add_left_comm (weight d s t.u) s, Nat.add_assoc d s]

def lengthOf (u : Shape) := weight 2 1 u
def singles (u : Shape) := weight 0 1 u

theorem length_spec (u : Shape) : lengthOf u = singles u + 2 * doubles u := by
  induction u with
  | nil => rfl
  | cons x u ih =>
    cases x with
    | false =>
      change 1 + lengthOf u = 1 + singles u + 2 * doubles u
      rw [ih, Nat.add_assoc]
    | true =>
      change 2 + lengthOf u = (0 + singles u) + 2 * (doubles u + 1)
      rw [ih, Nat.zero_add, Nat.mul_succ, Nat.add_comm 2, Nat.add_assoc]

theorem weight_doubles (u : Shape) : weight 1 0 u = doubles u := by
  induction u with
  | nil => rfl
  | cons x u ih =>
    cases x with
    | false => exact (Nat.zero_add _).trans ih
    | true => exact (Nat.add_comm 1 _).trans (congrArg Nat.succ ih)

theorem doubles_shape (t : Pieces) :
    doubles (shape t) = 1 + (doubles t.u + (doubles t.v + doubles t.w)) := by
  have h := weight_shape 1 0 t
  rw [weight_doubles, weight_doubles, weight_doubles, weight_doubles] at h
  exact h

theorem singles_shape (t : Pieces) :
    singles (shape t) = 1 + (singles t.u + (singles t.v + singles t.w)) :=
  weight_shape 0 1 t

def total (t : Pieces) := lengthOf t.u + (lengthOf t.v + lengthOf t.w)
def distance (m : Marked) := lengthOf (erase (word m))

theorem length_shape (t : Pieces) : lengthOf (shape t) = 3 + total t :=
  weight_shape 2 1 t

theorem length_forget (m : Marked) : distance m = 3 + total (forget m) := by
  unfold distance
  rw [erase_word, length_shape]

theorem length_restore (t : Pieces) : distance (restore t) = 3 + total t := by
  rw [length_forget, forget_restore]

/-- For every n, including n < 3, both maps restrict to the n-th layer.
    Each triple contributes once, with a length shift of exactly 3. -/
abbrev MarkedAt (n : Nat) := { m : Marked // distance m = n }
abbrev PiecesAt (n : Nat) := { t : Pieces // 3 + total t = n }

def forgetAt (n : Nat) (m : MarkedAt n) : PiecesAt n :=
  ⟨forget m.val, (length_forget m.val).symm.trans m.property⟩

def restoreAt (n : Nat) (t : PiecesAt n) : MarkedAt n :=
  ⟨restore t.val, (length_restore t.val).trans t.property⟩

theorem bijection_at (n : Nat) :
    (∀ m, restoreAt n (forgetAt n m) = m) ∧
    (∀ t, forgetAt n (restoreAt n t) = t) := by
  constructor
  · intro m
    exact Subtype.ext (restore_forget m.val)
  · intro t
    exact Subtype.ext (forget_restore t.val)

end Triple

#print axioms Triple.paint_append
#print axioms Triple.next_red
#print axioms Triple.join_paint
#print axioms Triple.restore_word
#print axioms Triple.forget_restore
#print axioms Triple.erase_append
#print axioms Triple.erase_word
#print axioms Triple.forced
#print axioms Triple.unique_first
#print axioms Triple.ordered
#print axioms Triple.erase_length
#print axioms Triple.marks
#print axioms Triple.cut_eq
#print axioms Triple.cancel_left
#print axioms Triple.marked_ext
#print axioms Triple.restore_forget
#print axioms Triple.bijection
#print axioms Triple.unique_restore
#print axioms Triple.letter_append
#print axioms Triple.at_marks
#print axioms Triple.restored_marks
#print axioms Triple.weight_append
#print axioms Triple.weight_shape
#print axioms Triple.length_spec
#print axioms Triple.weight_doubles
#print axioms Triple.doubles_shape
#print axioms Triple.singles_shape
#print axioms Triple.length_shape
#print axioms Triple.length_forget
#print axioms Triple.length_restore
#print axioms Triple.bijection_at
