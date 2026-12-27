/- Lean 4.37.1, Init only. Double-step indices start at 0.
   A03/B05. Colors are read after all S have been removed. -/
namespace Alternation

def Unique {α : Type} (P : α → Prop) : Prop :=
  ∃ x, P x ∧ ∀ y, P y → y = x

def ExactlyTwo {α : Type} (P : α → Prop) : Prop :=
  ∃ x y, x ≠ y ∧ ∀ z, P z ↔ z = x ∨ z = y

/-- No RR and no BB as contiguous subwords. -/
def Alternates (cs : List Bool) : Prop :=
  ∀ c : Bool, ¬ List.IsInfix [c, c] cs

theorem alternating_nil : Alternates [] := by
  intro c h
  obtain ⟨s, t, e⟩ := h
  cases s <;> cases e

theorem alternating_cons (b : Bool) (cs : List Bool) :
    Alternates (b :: cs) ↔ cs.head? ≠ some b ∧ Alternates cs := by
  constructor
  · intro h
    constructor
    · intro e
      cases cs with
      | nil => cases e
      | cons c tl =>
        have ec : c = b := Option.some.inj e
        subst c
        exact h b ⟨[], tl, rfl⟩
    · intro c g
      obtain ⟨s, t, e⟩ := g
      exact h c ⟨b :: s, t, congrArg (List.cons b) e⟩
  · intro h c g
    obtain ⟨s, t, e⟩ := g
    cases s with
    | nil =>
      have p : c = b ∧ c :: t = cs := List.cons.inj e
      apply h.1
      rw [← p.2, ← p.1]
      rfl
    | cons d s =>
      exact h.2 c ⟨s, t, (List.cons.inj e).2⟩

/-- The generator alternates by construction. Its correctness is proved
    against the independent forbidden-subword predicate above. -/
def run (b : Bool) : Nat → List Bool
  | 0 => []
  | k + 1 => b :: run (!b) k

theorem run_length (k : Nat) (b : Bool) : (run b k).length = k := by
  induction k generalizing b with
  | zero => rfl
  | succ k ih => exact congrArg Nat.succ (ih (!b))

theorem run_alternates (k : Nat) (b : Bool) : Alternates (run b k) := by
  induction k generalizing b with
  | zero => exact alternating_nil
  | succ k ih =>
    apply (alternating_cons b (run (!b) k)).2
    refine ⟨?_, ih (!b)⟩
    cases k with
    | zero => intro e; cases e
    | succ k =>
      intro e
      have bad : (!b) = b := Option.some.inj e
      cases b <;> cases bad

theorem run_complete (cs : List Bool) (b : Bool)
    (ha : Alternates cs) (hf : cs.head? = some b) :
    cs = run b cs.length := by
  induction cs generalizing b with
  | nil => cases hf
  | cons c tl ih =>
    have e : c = b := Option.some.inj hf
    subst c
    obtain ⟨hne, ht⟩ := (alternating_cons b tl).1 ha
    apply congrArg (List.cons b)
    cases tl with
    | nil => rfl
    | cons d ds =>
      have hd : d ≠ b := fun e => hne (congrArg some e)
      exact ih (!b) ht (congrArg some (Bool.eq_not_of_ne hd))

theorem given_first (k : Nat) (hk : 0 < k) (b : Bool) :
    Unique fun cs : List Bool =>
      cs.length = k ∧ Alternates cs ∧ cs.head? = some b := by
  cases k with
  | zero => exact False.elim (Nat.not_lt_zero 0 hk)
  | succ k =>
    refine ⟨run b (k+1), ⟨run_length _ _, run_alternates _ _, rfl⟩, ?_⟩
    intro cs h
    exact (run_complete cs b h.2.1 h.2.2).trans (congrArg (run b) h.1)

theorem run_classification (k : Nat) (cs : List Bool) :
    cs.length = k ∧ Alternates cs ↔ ∃ b, cs = run b k := by
  constructor
  · intro h
    rw [← h.1]
    cases cs with
    | nil => exact ⟨true, rfl⟩
    | cons c tl => exact ⟨c, run_complete _ c h.2 rfl⟩
  · rintro ⟨b, rfl⟩
    exact ⟨run_length _ _, run_alternates _ _⟩

theorem run_injective {k : Nat} (hk : 0 < k) {a b : Bool}
    (h : run a k = run b k) : a = b := by
  cases k with
  | zero => exact False.elim (Nat.not_lt_zero 0 hk)
  | succ k => exact (List.cons.inj h).1

theorem bool_pair {α : Type} {P : α → Prop} (f : Bool → α)
    (inj : ∀ {a b}, f a = f b → a = b)
    (all : ∀ z, P z ↔ ∃ b, z = f b) : ExactlyTwo P := by
  refine ⟨f false, f true, fun h => Bool.false_ne_true (inj h), ?_⟩
  intro z
  constructor
  · intro h
    obtain ⟨b, e⟩ := (all z).1 h
    cases b with
    | false => exact Or.inl e
    | true => exact Or.inr e
  · intro h
    apply (all z).2
    cases h with
    | inl e => exact ⟨false, e⟩
    | inr e => exact ⟨true, e⟩

theorem two_positive (k : Nat) (hk : 0 < k) :
    ExactlyTwo fun cs : List Bool => cs.length = k ∧ Alternates cs :=
  bool_pair (fun b => run b k) (run_injective hk) (run_classification k)

theorem unique_zero :
    Unique fun cs : List Bool => cs.length = 0 ∧ Alternates cs := by
  refine ⟨[], ⟨rfl, alternating_nil⟩, ?_⟩
  intro cs h
  obtain ⟨b, e⟩ := (run_classification 0 cs).1 h
  exact e

/-- Total zero-based index. A failed lookup returns none. -/
def nth : List Bool → Nat → Option Bool
  | [], _ => none
  | c :: _, 0 => some c
  | _ :: tl, j + 1 => nth tl j

/-- The first color needed to make position j red. -/
def redStart : Nat → Bool
  | 0 => true
  | j + 1 => !(redStart j)

theorem redStart_even (n : Nat) : redStart (2*n) = true := by
  induction n with
  | zero => rfl
  | succ n ih =>
    rw [Nat.mul_succ]
    exact (Bool.not_not (redStart (2*n))).trans ih

theorem redStart_odd (n : Nat) : redStart (2*n + 1) = false :=
  congrArg Bool.not (redStart_even n)

theorem parity (j : Nat) : (∃ n, j = 2*n) ∨ (∃ n, j = 2*n + 1) := by
  induction j with
  | zero => exact Or.inl ⟨0, rfl⟩
  | succ j ih =>
    cases ih with
    | inl h =>
      obtain ⟨n, rfl⟩ := h
      exact Or.inr ⟨n, rfl⟩
    | inr h =>
      obtain ⟨n, rfl⟩ := h
      exact Or.inl ⟨n+1, (Nat.mul_succ 2 n).symm⟩

theorem red_iff (k j : Nat) (b : Bool) :
    nth (run b k) j = some true ↔ j < k ∧ b = redStart j := by
  induction j generalizing k b with
  | zero =>
    cases k with
    | zero =>
      constructor
      · intro e; cases e
      · intro h; exact False.elim (Nat.not_lt_zero _ h.1)
    | succ k =>
      constructor
      · intro e; exact ⟨Nat.zero_lt_succ _, Option.some.inj e⟩
      · intro h; exact congrArg some h.2
  | succ j ih =>
    cases k with
    | zero =>
      constructor
      · intro e; cases e
      · intro h; exact False.elim (Nat.not_lt_zero _ h.1)
    | succ k =>
      constructor
      · intro h
        have g := (ih k (!b)).1 h
        exact ⟨Nat.succ_lt_succ g.1,
          (Bool.not_not b).symm.trans (congrArg Bool.not g.2)⟩
      · intro h
        apply (ih k (!b)).2
        exact ⟨Nat.lt_of_succ_lt_succ h.1,
          (congrArg Bool.not h.2).trans (Bool.not_not (redStart j))⟩

theorem red_unique_first (k j : Nat) (hj : j < k) :
    Unique fun b : Bool => nth (run b k) j = some true := by
  refine ⟨redStart j, (red_iff k j _).2 ⟨hj, rfl⟩, ?_⟩
  intro b h
  exact ((red_iff k j b).1 h).2

theorem red_unique_word (k j : Nat) (hj : j < k) :
    Unique fun cs : List Bool =>
      cs.length = k ∧ Alternates cs ∧ nth cs j = some true := by
  refine ⟨run (redStart j) k,
    ⟨run_length _ _, run_alternates _ _, (red_iff k j _).2 ⟨hj, rfl⟩⟩, ?_⟩
  intro cs h
  obtain ⟨b, e⟩ := (run_classification k cs).1 ⟨h.1, h.2.1⟩
  have g := h.2.2
  rw [e] at g
  exact e.trans (congrArg (fun a => run a k) ((red_iff k j b).1 g).2)

/- Lift the word results to arbitrary fixed S/D positions.
   Shape: false = S, true = D. Path: none = S, some true = R, some false = B. -/
abbrev Shape := List Bool
abbrev Path := List (Option Bool)

def erase (p : Path) : Shape := p.map Option.isSome
def colors (p : Path) : List Bool := p.filterMap id
def Valid (s : Shape) (p : Path) : Prop :=
  erase p = s ∧ Alternates (colors p)

def doubles : Shape → Nat
  | [] => 0
  | false :: s => doubles s
  | true :: s => doubles s + 1

def paint (b : Bool) : Shape → Path
  | [] => []
  | false :: s => none :: paint b s
  | true :: s => some b :: paint (!b) s

theorem colors_length (p : Path) : (colors p).length = doubles (erase p) := by
  induction p with
  | nil => rfl
  | cons x p ih =>
    cases x with
    | none => exact ih
    | some b => exact congrArg Nat.succ ih

theorem paint_spec (s : Shape) (b : Bool) :
    erase (paint b s) = s ∧ colors (paint b s) = run b (doubles s) := by
  induction s generalizing b with
  | nil => exact ⟨rfl, rfl⟩
  | cons x s ih =>
    cases x with
    | false => exact ⟨congrArg (List.cons false) (ih b).1, (ih b).2⟩
    | true =>
      exact ⟨congrArg (List.cons true) (ih (!b)).1,
        congrArg (List.cons b) (ih (!b)).2⟩

theorem path_ext {p q : Path} (he : erase p = erase q)
    (hc : colors p = colors q) : p = q := by
  induction p generalizing q with
  | nil =>
    cases q with
    | nil => rfl
    | cons y q => cases he
  | cons x p ih =>
    cases q with
    | nil => cases he
    | cons y q =>
      have he' : x.isSome = y.isSome ∧ erase p = erase q := List.cons.inj he
      have hxy := he'.1
      cases x with
      | none =>
        cases y with
        | none => exact congrArg (List.cons none) (ih he'.2 hc)
        | some d => cases hxy
      | some c =>
        cases y with
        | none => cases hxy
        | some d =>
          have hc' : c = d ∧ colors p = colors q := List.cons.inj hc
          rw [hc'.1, ih he'.2 hc'.2]

theorem paint_valid (s : Shape) (b : Bool) : Valid s (paint b s) := by
  obtain ⟨he, hc⟩ := paint_spec s b
  refine ⟨he, ?_⟩
  rw [hc]
  exact run_alternates _ _

theorem path_classification (s : Shape) (p : Path) :
    Valid s p ↔ ∃ b, p = paint b s := by
  constructor
  · intro h
    have len := (colors_length p).trans (congrArg doubles h.1)
    obtain ⟨b, e⟩ := (run_classification _ _).1 ⟨len, h.2⟩
    obtain ⟨he, hc⟩ := paint_spec s b
    exact ⟨b, path_ext (h.1.trans he.symm) (e.trans hc.symm)⟩
  · rintro ⟨b, rfl⟩
    exact paint_valid s b

theorem path_two_positive (s : Shape) (hk : 0 < doubles s) :
    ExactlyTwo (Valid s) := by
  apply bool_pair (fun b => paint b s) _ (path_classification s)
  intro a b e
  apply run_injective hk
  exact (paint_spec s a).2.symm.trans ((congrArg colors e).trans (paint_spec s b).2)

theorem path_unique_zero (s : Shape) (hk : doubles s = 0) :
    Unique (Valid s) ∧ ∀ p, Valid s p → (colors p).head? = none := by
  have empty : ∀ p, Valid s p → colors p = [] := by
    intro p h
    obtain ⟨b, rfl⟩ := (path_classification s p).1 h
    exact (paint_spec s b).2.trans (congrArg (run b) hk)
  constructor
  · refine ⟨paint true s, paint_valid _ _, ?_⟩
    intro p h
    apply path_ext (h.1.trans (paint_spec s true).1.symm)
    exact (empty p h).trans (empty _ (paint_valid s true)).symm
  · intro p h
    rw [empty p h]
    rfl

theorem path_given_first (s : Shape) (hk : 0 < doubles s) (b : Bool) :
    Unique fun p => Valid s p ∧ (colors p).head? = some b := by
  have head : (colors (paint b s)).head? = some b := by
    rw [(paint_spec s b).2]
    cases e : doubles s with
    | zero => rw [e] at hk; exact False.elim (Nat.not_lt_zero 0 hk)
    | succ k => rfl
  refine ⟨paint b s, ⟨paint_valid _ _, head⟩, ?_⟩
  intro p h
  apply path_ext (h.1.1.trans (paint_spec s b).1.symm)
  have len := (colors_length p).trans (congrArg doubles h.1.1)
  exact (run_complete _ b h.1.2 h.2).trans
    ((congrArg (run b) len).trans (paint_spec s b).2.symm)

theorem path_red_iff (s : Shape) (p : Path) (j : Nat) :
    Valid s p ∧ nth (colors p) j = some true ↔
    j < doubles s ∧ p = paint (redStart j) s := by
  constructor
  · intro h
    obtain ⟨b, rfl⟩ := (path_classification s p).1 h.1
    have e := h.2
    rw [(paint_spec s b).2] at e
    have g := (red_iff (doubles s) j b).1 e
    exact ⟨g.1, congrArg (fun a => paint a s) g.2⟩
  · rintro ⟨hj, rfl⟩
    refine ⟨paint_valid _ _, ?_⟩
    rw [(paint_spec s _).2]
    exact (red_iff _ j _).2 ⟨hj, rfl⟩

theorem path_red_unique (s : Shape) (j : Nat) (hj : j < doubles s) :
    Unique fun p => Valid s p ∧ nth (colors p) j = some true := by
  refine ⟨paint (redStart j) s, (path_red_iff s _ j).2 ⟨hj, rfl⟩, ?_⟩
  intro p h
  exact ((path_red_iff s p j).1 h).2

theorem path_zero_no_red (s : Shape) (hk : doubles s = 0) (j : Nat) :
    ¬ ∃ p, Valid s p ∧ nth (colors p) j = some true := by
  rintro ⟨p, h⟩
  have hj := ((path_red_iff s p j).1 h).1
  rw [hk] at hj
  exact Nat.not_lt_zero j hj

/- The selected D can also be specified by its location in a fixed
   uncolored word u D v. Both u and v may be empty. -/
theorem split_D (u v : Shape) (p : Path) (he : erase p = u ++ true :: v) :
    ∃ l b r, p = l ++ some b :: r ∧ erase l = u ∧ erase r = v := by
  induction u generalizing p with
  | nil =>
    cases p with
    | nil => cases he
    | cons x p =>
      have h : x.isSome = true ∧ erase p = v := List.cons.inj he
      cases x with
      | none => exact False.elim (Bool.false_ne_true h.1)
      | some b => exact ⟨[], b, p, rfl, rfl, h.2⟩
  | cons a u ih =>
    cases p with
    | nil => cases he
    | cons x p =>
      have h : x.isSome = a ∧ erase p = u ++ true :: v := List.cons.inj he
      obtain ⟨l, b, r, e, hl, hr⟩ := ih _ h.2
      refine ⟨x :: l, b, r, congrArg (List.cons x) e, ?_, hr⟩
      change x.isSome :: erase l = a :: u
      rw [h.1, hl]

theorem nth_split (l r : Path) (b : Bool) :
    nth (colors (l ++ some b :: r)) (doubles (erase l)) = some b := by
  induction l with
  | nil => rfl
  | cons x l ih =>
    cases x with
    | none => exact ih
    | some d => exact ih

theorem split_index_bound (u v : Shape) :
    doubles u < doubles (u ++ true :: v) := by
  induction u with
  | nil => exact Nat.zero_lt_succ _
  | cons x u ih =>
    cases x with
    | false => exact ih
    | true => exact Nat.succ_lt_succ ih

def RedAtSplit (u v : Shape) (p : Path) : Prop :=
  Valid (u ++ true :: v) p ∧
  ∃ l r, p = l ++ some true :: r ∧ erase l = u ∧ erase r = v

theorem split_red_iff (u v : Shape) (p : Path) :
    RedAtSplit u v p ↔ p = paint (redStart (doubles u)) (u ++ true :: v) := by
  have spec := path_red_iff (u ++ true :: v) p (doubles u)
  constructor
  · rintro ⟨h, l, r, e, hl, _⟩
    have red := nth_split l r true
    rw [← e, hl] at red
    exact (spec.1 ⟨h, red⟩).2
  · intro e
    obtain ⟨h, red⟩ := spec.2 ⟨split_index_bound u v, e⟩
    obtain ⟨l, b, r, ep, hl, hr⟩ := split_D u v p h.1
    have hb := nth_split l r b
    rw [← ep, hl] at hb
    have eb := Option.some.inj (hb.symm.trans red)
    subst b
    exact ⟨h, l, r, ep, hl, hr⟩

theorem split_red_unique (u v : Shape) : Unique (RedAtSplit u v) := by
  refine ⟨paint (redStart (doubles u)) (u ++ true :: v),
    (split_red_iff u v _).2 rfl, ?_⟩
  intro p hp
  exact (split_red_iff u v p).1 hp

end Alternation

#print axioms Alternation.alternating_nil
#print axioms Alternation.alternating_cons
#print axioms Alternation.run_length
#print axioms Alternation.run_alternates
#print axioms Alternation.run_complete
#print axioms Alternation.given_first
#print axioms Alternation.run_classification
#print axioms Alternation.run_injective
#print axioms Alternation.bool_pair
#print axioms Alternation.two_positive
#print axioms Alternation.unique_zero
#print axioms Alternation.redStart_even
#print axioms Alternation.redStart_odd
#print axioms Alternation.parity
#print axioms Alternation.red_iff
#print axioms Alternation.red_unique_first
#print axioms Alternation.red_unique_word
#print axioms Alternation.colors_length
#print axioms Alternation.paint_spec
#print axioms Alternation.path_ext
#print axioms Alternation.paint_valid
#print axioms Alternation.path_classification
#print axioms Alternation.path_two_positive
#print axioms Alternation.path_unique_zero
#print axioms Alternation.path_given_first
#print axioms Alternation.path_red_iff
#print axioms Alternation.path_red_unique
#print axioms Alternation.path_zero_no_red
#print axioms Alternation.split_D
#print axioms Alternation.nth_split
#print axioms Alternation.split_index_bound
#print axioms Alternation.split_red_iff
#print axioms Alternation.split_red_unique
