/-!
A01–A02, edition 003, lines 13, 23, 31 and 55–57.
Only Lean's implicit Init is used. Words are read from left to right.
-/
namespace Paths

abbrev Word := List Bool
abbrev S := false
abbrev D := true

def step : Bool → Nat
  | false => 1
  | true => 2

def toParts (w : Word) := w.map step

/-- This inverse is only used on lists whose parts are 1 or 2. -/
def fromParts (p : List Nat) : Word := p.map (fun a => a == 2)

def distance (w : Word) := (toParts w).sum

def Composition (n : Nat) (p : List Nat) : Prop :=
  (∀ a ∈ p, a = 1 ∨ a = 2) ∧ p.sum = n

theorem from_to (w : Word) : fromParts (toParts w) = w := by
  induction w with
  | nil => rfl
  | cons a w ih =>
    change (step a == 2) :: fromParts (toParts w) = a :: w
    rw [ih]
    cases a <;> rfl

theorem to_from {n : Nat} {p : List Nat} (h : Composition n p) :
    toParts (fromParts p) = p ∧ distance (fromParts p) = n := by
  have inv : toParts (fromParts p) = p := by
    obtain ⟨valid, -⟩ := h
    induction p with
    | nil => rfl
    | cons a p ih =>
      change step (a == 2) :: toParts (fromParts p) = a :: p
      rw [ih (fun b hb => valid b (.tail _ hb))]
      rcases valid a (.head _) with rfl | rfl <;> rfl
  exact ⟨inv, (congrArg List.sum inv).trans h.2⟩

theorem toParts_valid (w : Word) : Composition (distance w) (toParts w) := by
  refine ⟨?_, rfl⟩
  induction w with
  | nil => exact fun _ h => nomatch h
  | cons a w ih =>
    intro b hb
    rcases List.mem_cons.mp hb with rfl | h
    · cases a
      · exact .inl rfl
      · exact .inr rfl
    · exact ih b h

theorem counts (w : Word) :
    w.length = w.count S + w.count D ∧
    distance w = w.count S + 2 * w.count D := by
  induction w with
  | nil => exact ⟨rfl, rfl⟩
  | cons a w ih =>
    change w.length + 1 = _ ∧ step a + distance w = _
    rw [ih.1, ih.2]
    cases a
    · rw [List.count_cons_self, List.count_cons_of_ne (by decide : S ≠ D)]
      constructor
      · exact Nat.add_right_comm _ _ _
      · rw [Nat.add_comm (step false), Nat.add_right_comm _ 1]
        rfl
    · rw [List.count_cons_self, List.count_cons_of_ne (by decide : D ≠ S)]
      constructor
      · exact Nat.add_assoc _ _ _
      · rw [Nat.add_comm (step true), Nat.add_assoc, Nat.mul_succ]
        rfl

theorem A01 (n : Nat) (w : Word) (h : distance w = n) :
    Composition n (toParts w) ∧ fromParts (toParts w) = w ∧
    w.length = w.count S + w.count D ∧ n = w.count S + 2 * w.count D ∧
    w.count D ≤ n / 2 ∧ w.count S = n - 2 * w.count D ∧ w.length = n - w.count D := by
  subst n
  obtain ⟨len, dist⟩ := counts w
  refine ⟨toParts_valid w, from_to w, len, dist, ?_, ?_, ?_⟩
  · apply (Nat.le_div_iff_mul_le (by decide : 0 < 2)).mpr
    rw [dist, Nat.mul_comm]
    exact Nat.le_add_left _ _
  · rw [dist, Nat.add_sub_cancel]
  · rw [dist, Nat.two_mul, ← Nat.add_assoc, Nat.add_sub_cancel, len]

/-- Enumerate by last letter. The two branches are disjoint even if
    the earlier letters happen to have the same shape. -/
def words : Nat → List Word
  | 0 => [[]]
  | 1 => [[S]]
  | n + 2 => (words (n+1)).map (fun w => w ++ [S]) ++
             (words n).map (fun w => w ++ [D])

def fib : Nat → Nat
  | 0 => 0
  | 1 => 1
  | n + 2 => fib (n+1) + fib n

private theorem twoStep {P : Nat → Prop} (h₀ : P 0) (h₁ : P 1)
    (next : ∀ n, P n → P (n+1) → P (n+2)) (n : Nat) : P n := by
  suffices P n ∧ P (n+1) from this.1
  induction n with
  | zero => exact ⟨h₀, h₁⟩
  | succ i ih => exact ⟨ih.2, next i ih.1 ih.2⟩

/- Small constructive list lemmas keep the proofs independent of choice
   and quotient soundness, including the no-duplicates argument. -/
theorem map_mem {α β : Type} {x : β} {f : α → β} {xs : List α} :
    x ∈ xs.map f ↔ ∃ y ∈ xs, f y = x := by
  induction xs with
  | nil =>
    constructor
    · exact fun h => nomatch h
    · rintro ⟨y, hy, _⟩
      exact nomatch hy
  | cons a xs ih =>
    constructor
    · intro h
      rcases List.mem_cons.mp h with rfl | h
      · exact ⟨a, .head _, rfl⟩
      · obtain ⟨y, hy, eq⟩ := ih.mp h
        exact ⟨y, .tail _ hy, eq⟩
    · rintro ⟨y, hy, rfl⟩
      rcases List.mem_cons.mp hy with rfl | h
      · exact .head _
      · exact .tail _ (ih.mpr ⟨y, h, rfl⟩)

theorem map_unique {α β : Type} {f : α → β} (hf : Function.Injective f)
    {xs : List α} (h : xs.Nodup) : (xs.map f).Nodup := by
  induction xs with
  | nil => exact .nil
  | cons a xs ih =>
    obtain ⟨ha, ht⟩ := List.nodup_cons.mp h
    apply List.nodup_cons.mpr
    refine ⟨?_, ih ht⟩
    intro hm
    obtain ⟨b, hb, eq⟩ := map_mem.mp hm
    exact ha (hf eq ▸ hb)

private theorem append_unique {α : Type} {xs ys : List α}
    (hx : xs.Nodup) (hy : ys.Nodup) (apart : ∀ a ∈ xs, a ∉ ys) :
    (xs ++ ys).Nodup := by
  induction xs with
  | nil => exact hy
  | cons a xs ih =>
    obtain ⟨ha, ht⟩ := List.nodup_cons.mp hx
    apply List.nodup_cons.mpr
    refine ⟨?_, ih ht (fun b hb => apart b (.tail a hb))⟩
    intro h
    exact (List.mem_append.mp h).elim ha (apart a (.head _))

theorem nodup_words (n : Nat) : (words n).Nodup := by
  induction n using twoStep with
  | h₀ => exact .cons (fun _ h => nomatch h) .nil
  | h₁ => exact .cons (fun _ h => nomatch h) .nil
  | next n h₀ h₁ =>
    rw [words]
    apply append_unique
    · exact map_unique (fun _ _ e => (List.append_singleton_inj.mp e).1) h₁
    · exact map_unique (fun _ _ e => (List.append_singleton_inj.mp e).1) h₀
    · intro w hs hd
      obtain ⟨u, _, eu⟩ := map_mem.mp hs
      obtain ⟨v, _, ev⟩ := map_mem.mp hd
      have eq : S = D := (List.append_singleton_inj.mp (eu.trans ev.symm)).2
      exact nomatch eq

theorem length_words (n : Nat) : (words n).length = fib (n+1) := by
  induction n using twoStep with
  | h₀ => rfl
  | h₁ => rfl
  | next n h₀ h₁ =>
    rw [words, List.length_append, List.length_map, List.length_map, h₁, h₀]
    rfl

theorem distance_zero (w : Word) : distance w = 0 ↔ w = [] := by
  cases w with
  | nil => exact ⟨fun _ => rfl, fun _ => rfl⟩
  | cons a w =>
    change step a + distance w = 0 ↔ _
    rw [Nat.add_comm]
    cases a
    · exact ⟨(fun h => nomatch h), (fun h => nomatch h)⟩
    · exact ⟨(fun h => nomatch h), (fun h => nomatch h)⟩

theorem distance_one (w : Word) : distance w = 1 ↔ w = [S] := by
  cases w with
  | nil => exact ⟨(fun h => nomatch h), (fun h => nomatch h)⟩
  | cons a w =>
    change step a + distance w = 1 ↔ _
    rw [Nat.add_comm]
    cases a
    · change (distance w).succ = Nat.succ 0 ↔ S :: w = [S]
      rw [Nat.succ_inj, distance_zero]
      exact ⟨fun h => congrArg (List.cons S) h, fun h => (List.cons.inj h).2⟩
    · exact ⟨(fun h => nomatch h), (fun h => nomatch (List.cons.inj h).1)⟩

theorem distance_append (u v : Word) : distance (u ++ v) = distance u + distance v := by
  unfold distance toParts
  rw [List.map_append, List.sum_append]

private theorem no_empty_extension (xs : List Word) (a : Bool) :
    [] ∉ xs.map (fun u => u ++ [a]) := by
  intro h
  obtain ⟨u, _, eq⟩ := map_mem.mp h
  have len := congrArg List.length eq
  rw [List.length_append] at len
  exact Nat.succ_ne_zero _ len

private theorem snoc_mem (u : Word) (a b : Bool) (xs : List Word) :
    (u ++ [a]) ∈ xs.map (fun v => v ++ [b]) ↔ u ∈ xs ∧ b = a := by
  constructor
  · intro h
    obtain ⟨v, hv, eq⟩ := map_mem.mp h
    obtain ⟨rfl, ba⟩ := List.append_singleton_inj.mp eq
    exact ⟨hv, ba⟩
  · rintro ⟨hu, rfl⟩
    exact map_mem.mpr ⟨u, hu, rfl⟩

theorem mem_words (n : Nat) (w : Word) : w ∈ words n ↔ distance w = n := by
  induction n using twoStep generalizing w with
  | h₀ => rw [words, List.mem_singleton, distance_zero]
  | h₁ => rw [words, List.mem_singleton, distance_one]
  | next n h₀ h₁ =>
    rw [words, List.mem_append]
    rcases List.eq_nil_or_concat w with rfl | ⟨u, a, rfl⟩
    · constructor
      · exact fun h => False.elim (h.elim (no_empty_extension _ _) (no_empty_extension _ _))
      · exact fun h => nomatch h
    · rw [List.concat_eq_append, snoc_mem, snoc_mem, distance_append, h₀, h₁]
      cases a
      · change (_ ∧ S = S) ∨ (_ ∧ D = S) ↔ (distance u).succ = (n+1).succ
        rw [Nat.succ_inj]
        exact ⟨fun h => h.elim And.left (fun h => nomatch h.2),
          fun h => .inl ⟨h, rfl⟩⟩
      · change (_ ∧ S = D) ∨ (_ ∧ D = D) ↔ (distance u).succ.succ = n.succ.succ
        rw [Nat.succ_inj, Nat.succ_inj]
        exact ⟨fun h => h.elim (fun h => nomatch h.2) And.left,
          fun h => .inr ⟨h, rfl⟩⟩

/-- Cardinality is the length of a finite enumeration certified both
    duplicate-free and exact, including n = 0. -/
theorem A02 (n : Nat) :
    (words n).Nodup ∧ (∀ w, w ∈ words n ↔ distance w = n) ∧
    (words n).length = fib (n+1) :=
  ⟨nodup_words n, mem_words n, length_words n⟩

/-- The same certificate for ordered compositions as actual lists of naturals. -/
theorem A02_compositions (n : Nat) :
    ((words n).map toParts).Nodup ∧
    (∀ p, p ∈ (words n).map toParts ↔ Composition n p) ∧
    ((words n).map toParts).length = fib (n+1) := by
  have inj : Function.Injective toParts := by
    intro u v h
    exact (from_to u).symm.trans ((congrArg fromParts h).trans (from_to v))
  refine ⟨map_unique inj (nodup_words n), ?_, ?_⟩
  · intro p
    constructor
    · intro hp
      obtain ⟨w, hw, rfl⟩ := map_mem.mp hp
      exact (A01 n w ((mem_words n w).mp hw)).1
    · intro hp
      obtain ⟨inv, dist⟩ := to_from hp
      exact map_mem.mpr ⟨fromParts p, (mem_words n _).mpr dist, inv⟩
  · rw [List.length_map, length_words]

#print axioms from_to
#print axioms to_from
#print axioms toParts_valid
#print axioms counts
#print axioms A01
#print axioms nodup_words
#print axioms length_words
#print axioms distance_zero
#print axioms distance_one
#print axioms distance_append
#print axioms mem_words
#print axioms A02
#print axioms A02_compositions

end Paths
