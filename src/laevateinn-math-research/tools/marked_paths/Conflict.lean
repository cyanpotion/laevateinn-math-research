/-
D07 · 独立核验。标记固定在左右段之间，允许任一段含任意多个未标记 S。
conflict_iff 给出分段交替却在合并后违规的着色存在的充要条件。
shortest_iff 按 s + 2k 比较全部冲突词，唯一最短词为 D S D。
shortest_weights 验证合法及分段着色列表的完备性、无重复、逐项权和总权。
本文件不依赖外部包。末尾的 #print axioms 只供本机复核。

A marked word is (u, v), with the distinguished S inserted between
the two lists. In an uncolored word false = S and true = D. In a colored
word none = S, some true = R and some false = B. Unmarked S's are retained.
-/
namespace Conflict

abbrev Word := List Bool
abbrev Colored := List (Option Bool)
abbrev Split := Colored × Colored

def erase (w : Colored) : Word := w.map Option.isSome
def colors (w : Colored) : List Bool := w.filterMap id
def whole (p : Split) : Colored := p.1 ++ none :: p.2
def weight (p : Split) : Nat := 1 + p.1.count (some true)

def Alternates (w : Colored) : Prop :=
  ∀ b : Bool, ¬ [b, b] <:+: colors w

def Fits (u v : Word) (p : Split) : Prop :=
  erase p.1 = u ∧ erase p.2 = v

def Legal (u v : Word) (p : Split) : Prop :=
  Fits u v p ∧ Alternates (whole p)

def Independent (u v : Word) (p : Split) : Prop :=
  Fits u v p ∧ Alternates p.1 ∧ Alternates p.2

def ConflictAt (u v : Word) : Prop :=
  ∃ p, Independent u v p ∧ ¬ Legal u v p

theorem colors_whole (p : Split) :
    colors (whole p) = colors p.1 ++ colors p.2 := by
  unfold whole colors
  rw [List.filterMap_append]
  rfl

theorem legal_is_independent {u v : Word} {p : Split}
    (h : Legal u v p) : Independent u v p := by
  have alt := h.2
  unfold Alternates at alt
  rw [colors_whole] at alt
  exact ⟨h.1, fun b h' => alt b (h'.trans List.infix_append_left),
    fun b h' => alt b (h'.trans List.infix_append_right)⟩

theorem empty_colors (w : Colored) :
    colors w = [] ↔ true ∉ erase w := by
  induction w with
  | nil => simp [colors, erase]
  | cons a t ih =>
    cases a with
    | none =>
      change colors t = [] ↔ true ∉ false :: erase t
      rw [ih]
      simp only [List.mem_cons, Bool.true_eq_false, false_or]
    | some b =>
      change b :: colors t = [] ↔ true ∉ true :: erase t
      simp only [List.cons_ne_nil, List.mem_cons, true_or, not_true_eq_false]

theorem conflict_requires_both {u v : Word} (h : ConflictAt u v) :
    true ∈ u ∧ true ∈ v := by
  obtain ⟨p, ⟨fit, left, right⟩, bad⟩ := h
  have joint : ¬ Alternates (whole p) := fun alt => bad ⟨fit, alt⟩
  unfold Alternates at joint
  rw [colors_whole] at joint
  constructor
  · by_cases hu : true ∈ u
    · exact hu
    · rw [← fit.1, ← empty_colors] at hu
      rw [hu, List.nil_append] at joint
      exact False.elim (joint right)
  · by_cases hv : true ∈ v
    · exact hv
    · rw [← fit.2, ← empty_colors] at hv
      rw [hv, List.append_nil] at joint
      exact False.elim (joint left)

/-- Start with b. Only a D toggles the next color. -/
def paint (b : Bool) : Word → Colored
  | [] => []
  | false :: t => none :: paint b t
  | true :: t => some b :: paint (!b) t

theorem paint_spec (w : Word) (b : Bool) :
    erase (paint b w) = w ∧ Alternates (paint b w) ∧
    (colors (paint b w) = [] ∨ ∃ t, colors (paint b w) = b :: t) := by
  induction w generalizing b with
  | nil =>
    refine ⟨rfl, ?_, Or.inl rfl⟩
    intro c bad
    exact List.cons_ne_nil _ _ (List.infix_nil.mp bad)
  | cons d w ih =>
    cases d with
    | false =>
      obtain ⟨he, ha, hf⟩ := ih b
      exact ⟨congrArg (List.cons false) he, ha, hf⟩
    | true =>
      obtain ⟨he, ha, hf⟩ := ih (!b)
      refine ⟨congrArg (List.cons true) he, ?_, Or.inr ⟨_, rfl⟩⟩
      intro c bad
      change [c, c] <:+: b :: colors (paint (!b) w) at bad
      rcases List.infix_cons_iff.mp bad with ⟨t, eq⟩ | tail
      · change c :: c :: t = b :: colors (paint (!b) w) at eq
        obtain ⟨rfl, eq'⟩ := List.cons.inj eq
        rcases hf with empty | ⟨s, start⟩
        · rw [empty] at eq'
          contradiction
        · rw [start] at eq'
          have no := (List.cons.inj eq').1
          cases c <;> contradiction
      · exact ha c tail

theorem paint_starts {w : Word} (hw : true ∈ w) (b : Bool) :
    ∃ t, colors (paint b w) = b :: t := by
  obtain ⟨he, _, hempty | hf⟩ := paint_spec w b
  · have no := (empty_colors _).mp hempty
    rw [he] at no
    exact False.elim (no hw)
  · exact hf

theorem alt_reverse {w : Colored} (h : Alternates w) :
    Alternates w.reverse := by
  intro b bad
  unfold colors at bad
  rw [List.filterMap_reverse] at bad
  exact h b (List.reverse_infix.mp (show [b, b].reverse <:+: (colors w).reverse from bad))

/-- Paint outwards from the mark on both sides. The adjacent doubles are red. -/
theorem conflict_of_both {u v : Word} (hu : true ∈ u) (hv : true ∈ v) :
    ConflictAt u v := by
  have hrev := List.mem_reverse.mpr hu
  obtain ⟨l, hl⟩ := paint_starts hrev true
  obtain ⟨r, hr⟩ := paint_starts hv true
  obtain ⟨el, al, _⟩ := paint_spec u.reverse true
  obtain ⟨er, ar, _⟩ := paint_spec v true
  let p : Split := ((paint true u.reverse).reverse, paint true v)
  have he : erase p.1 = u := by
    change (paint true u.reverse).reverse.map Option.isSome = u
    rw [List.map_reverse, show (paint true u.reverse).map Option.isSome = u.reverse from el,
        List.reverse_reverse]
  refine ⟨p, ⟨⟨he, er⟩, alt_reverse al, ar⟩, ?_⟩
  intro legal
  apply legal.2 true
  rw [colors_whole]
  change [true, true] <:+:
    colors (paint true u.reverse).reverse ++ colors (paint true v)
  have left : colors (paint true u.reverse).reverse = (colors (paint true u.reverse)).reverse :=
    List.filterMap_reverse
  rw [left, hl, hr, List.reverse_cons, List.append_assoc]
  have both := List.infix_append l.reverse [true, true] r
  rw [List.append_assoc] at both
  exact both

theorem conflict_iff (u v : Word) :
    ConflictAt u v ↔ true ∈ u ∧ true ∈ v :=
  ⟨conflict_requires_both, fun h => conflict_of_both h.1 h.2⟩

/-- On a side without D the uncolored word determines the entire colored side. -/
theorem no_double_unique {x y : Colored} (same : erase x = erase y)
    (empty : true ∉ erase x) : x = y := by
  induction x generalizing y with
  | nil =>
    have hy : y.map Option.isSome = [] := same.symm
    exact (List.map_eq_nil_iff.mp hy).symm
  | cons a x ih =>
    cases a with
    | some b => exact False.elim (empty List.mem_cons_self)
    | none =>
      cases y with
      | nil => contradiction
      | cons b y =>
        change false :: erase x = b.isSome :: erase y at same
        obtain ⟨head, tail⟩ := List.cons.inj same
        cases b with
        | some _ => contradiction
        | none =>
          have hx : true ∉ erase x := fun h => empty (List.mem_cons_of_mem _ h)
          exact congrArg (List.cons none) (ih tail hx)

theorem independent_iff_legal (u v : Word) :
    (∀ p, Independent u v p ↔ Legal u v p) ↔ true ∉ u ∨ true ∉ v := by
  constructor
  · intro eq
    by_cases hu : true ∈ u
    · right
      intro hv
      obtain ⟨p, separate, bad⟩ := conflict_of_both hu hv
      exact bad ((eq p).mp separate)
    · exact Or.inl hu
  · intro empty p
    refine ⟨?_, legal_is_independent⟩
    intro separate
    refine ⟨separate.1, ?_⟩
    intro b duplicate
    have bad : ConflictAt u v := ⟨p, separate, fun ok => ok.2 b duplicate⟩
    obtain ⟨hu, hv⟩ := conflict_requires_both bad
    exact empty.elim (fun no => no hu) (fun no => no hv)

/-- Physical length s + 2k, including the distinguished unit step in span. -/
def width (w : Word) : Nat := w.count false + 2 * w.count true
def span (u v : Word) : Nat := width (u ++ false :: v)

theorem width_S (w : Word) : width (false :: w) = 1 + width w := by
  unfold width
  rw [List.count_cons_self, List.count_cons_of_ne (by decide : false ≠ true),
      Nat.add_comm _ 1, Nat.add_assoc]

theorem width_D (w : Word) : width (true :: w) = 2 + width w := by
  unfold width
  rw [List.count_cons_of_ne (by decide : true ≠ false), List.count_cons_self,
      Nat.mul_succ, ← Nat.add_assoc, Nat.add_comm _ 2]

theorem span_eq (u v : Word) : span u v = width u + (1 + width v) := by
  unfold span
  rw [← width_S]
  unfold width
  rw [List.count_append, List.count_append, Nat.mul_add, Nat.add_add_add_comm]

theorem width_zero {w : Word} (h : width w = 0) : w = [] := by
  cases w with
  | nil => rfl
  | cons d t =>
    cases d <;> simp only [width_S, width_D, Nat.add_eq_zero_iff] at h
    all_goals
      have := h.1
      contradiction

theorem side_bound {w : Word} (h : true ∈ w) :
    2 ≤ width w ∧ (width w ≤ 2 → w = [true]) := by
  induction w with
  | nil => contradiction
  | cons d t ih =>
    cases d with
    | false =>
      have ht := (ih ((List.mem_cons.mp h).resolve_left (by decide))).1
      rw [width_S]
      exact ⟨Nat.le_trans ht (Nat.le_add_left _ 1), fun le =>
        False.elim (Nat.not_succ_le_self 2 (Nat.le_trans (Nat.add_le_add_left ht 1) le))⟩
    | true =>
      rw [width_D]
      refine ⟨Nat.le_add_right _ _, fun le => ?_⟩
      have zero : width t ≤ 0 := Nat.le_of_add_le_add_left (a := 2) le
      rw [width_zero (Nat.eq_zero_of_le_zero zero)]

theorem lower_bound {u v : Word} (h : ConflictAt u v) : 5 ≤ span u v := by
  obtain ⟨hu, hv⟩ := conflict_requires_both h
  rw [span_eq]
  exact Nat.add_le_add (side_bound hu).1 (Nat.add_le_add_left (side_bound hv).1 1)

theorem dsd_conflict : ConflictAt [true] [true] :=
  conflict_of_both (by decide) (by decide)

theorem dsd_span : span [true] [true] = 5 := rfl

theorem small_iff (u v : Word) :
    ConflictAt u v ∧ span u v ≤ 5 ↔ u = [true] ∧ v = [true] := by
  constructor
  · rintro ⟨bad, le⟩
    obtain ⟨hu, hv⟩ := conflict_requires_both bad
    obtain ⟨lu, eu⟩ := side_bound hu
    obtain ⟨lv, ev⟩ := side_bound hv
    rw [span_eq] at le
    have left : width u + 3 ≤ 2 + 3 :=
      Nat.le_trans (Nat.add_le_add_left (Nat.add_le_add_left lv 1) _) le
    have right : 2 + (1 + width v) ≤ 2 + (1 + 2) :=
      Nat.le_trans (Nat.add_le_add_right lu _) le
    exact ⟨eu (Nat.le_of_add_le_add_right left),
      ev (Nat.le_of_add_le_add_left (Nat.le_of_add_le_add_left right))⟩
  · rintro ⟨rfl, rfl⟩
    exact ⟨dsd_conflict, Nat.le_of_eq dsd_span⟩

def Shortest (u v : Word) : Prop :=
  ConflictAt u v ∧ ∀ x y, ConflictAt x y → span u v ≤ span x y

theorem shortest_iff (u v : Word) :
    Shortest u v ↔ u = [true] ∧ v = [true] := by
  constructor
  · intro h
    exact (small_iff u v).mp ⟨h.1, h.2 _ _ dsd_conflict⟩
  · rintro ⟨rfl, rfl⟩
    exact ⟨dsd_conflict, fun _ _ h => lower_bound h⟩

/-- The two entries give the left and right colors of D S D. -/
def pair (a b : Bool) : Split := ([some a], [some b])

def legalDSD : List Split :=
  [pair true false, pair false true]

def independentDSD : List Split :=
  [pair true false, pair true true, pair false true, pair false false]

theorem one_double {w : Colored} (h : erase w = [true]) :
    ∃ b, w = [some b] := by
  cases w with
  | nil => contradiction
  | cons a t =>
    change a.isSome :: t.map Option.isSome = [true] at h
    obtain ⟨head, tail⟩ := List.cons.inj h
    rw [List.map_eq_nil_iff.mp tail]
    cases a with
    | none => contradiction
    | some b => exact ⟨b, rfl⟩

theorem dsd_shape {p : Split} (h : Fits [true] [true] p) :
    ∃ a b, p = pair a b := by
  obtain ⟨a, ha⟩ := one_double h.1
  obtain ⟨b, hb⟩ := one_double h.2
  exact ⟨a, b, Prod.ext ha hb⟩

theorem single_alt (b : Bool) : Alternates [some b] := by
  intro c bad
  exact Nat.not_succ_le_self 1 bad.length_le

theorem pair_legal (a b : Bool) :
    Legal [true] [true] (pair a b) ↔ a ≠ b := by
  constructor
  · intro h eq
    subst b
    exact h.2 a (List.infix_refl [a, a])
  · intro ne
    refine ⟨⟨rfl, rfl⟩, ?_⟩
    intro c bad
    have eq : [c, c] = [a, b] := bad.eq_of_length rfl
    obtain ⟨left, right⟩ := List.cons.inj eq
    exact ne (left.symm.trans (List.cons.inj right).1)

theorem legal_exhaustive (p : Split) :
    Legal [true] [true] p ↔ p ∈ legalDSD := by
  constructor
  · intro h
    obtain ⟨a, b, rfl⟩ := dsd_shape h.1
    have ne := (pair_legal a b).mp h
    cases a <;> cases b <;> first | contradiction | decide
  · intro h
    rw [legalDSD, List.mem_cons, List.mem_singleton] at h
    rcases h with rfl | rfl <;> exact (pair_legal _ _).mpr (by decide)

theorem independent_exhaustive (p : Split) :
    Independent [true] [true] p ↔ p ∈ independentDSD := by
  constructor
  · intro h
    obtain ⟨a, b, rfl⟩ := dsd_shape h.1
    cases a <;> cases b <;> decide
  · intro h
    rw [independentDSD, List.mem_cons, List.mem_cons, List.mem_cons, List.mem_singleton] at h
    rcases h with rfl | rfl | rfl | rfl <;>
      exact ⟨⟨rfl, rfl⟩, single_alt _, single_alt _⟩

/-- All and only the specified assignments occur, once each. Totals are
computed from their left prefixes with the distinguished S worth one. -/
def ExactWeights (P : Split → Prop) (xs : List Split) (ws : List Nat) (n : Nat) : Prop :=
  (∀ p, P p ↔ p ∈ xs) ∧ xs.Nodup ∧ xs.map weight = ws ∧ (xs.map weight).sum = n

theorem shortest_weights {u v : Word} (h : Shortest u v) :
    span u v = 5 ∧
    ExactWeights (Legal u v) legalDSD [2, 1] 3 ∧
    ExactWeights (Independent u v) independentDSD [2, 2, 1, 1] 6 := by
  obtain ⟨rfl, rfl⟩ := (shortest_iff u v).mp h
  exact ⟨dsd_span, ⟨legal_exhaustive, by decide, rfl, rfl⟩,
    ⟨independent_exhaustive, by decide, rfl, rfl⟩⟩

#print axioms colors_whole
#print axioms legal_is_independent
#print axioms empty_colors
#print axioms conflict_requires_both
#print axioms paint_spec
#print axioms paint_starts
#print axioms alt_reverse
#print axioms conflict_of_both
#print axioms conflict_iff
#print axioms no_double_unique
#print axioms independent_iff_legal
#print axioms width_S
#print axioms width_D
#print axioms span_eq
#print axioms width_zero
#print axioms side_bound
#print axioms lower_bound
#print axioms dsd_conflict
#print axioms dsd_span
#print axioms small_iff
#print axioms shortest_iff
#print axioms one_double
#print axioms dsd_shape
#print axioms single_alt
#print axioms pair_legal
#print axioms legal_exhaustive
#print axioms independent_exhaustive
#print axioms shortest_weights

end Conflict
