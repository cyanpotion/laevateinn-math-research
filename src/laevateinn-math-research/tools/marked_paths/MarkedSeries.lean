import Series

/- B02, B03 and B07. S = false, D = true. A marked S is the cut between two words. -/
namespace MarkedSeries
open B01

abbrev W := List Bool
abbrev Pair := W × W
abbrev Triple := W × W × W

def width : W → Nat
  | [] => 0
  | false :: u => width u + 1
  | true :: u => width u + 2

theorem width_append (u v : W) : width (u ++ v) = width u + width v := by
  induction u with
  | nil => exact (Nat.zero_add _).symm
  | cons a u ih =>
    cases a <;> simp only [List.cons_append, width, ih] <;> rw [Nat.add_right_comm]

def blocks : Nat → List W
  | 0 => [[]]
  | 1 => [[false]]
  | n+2 => (blocks (n+1)).map (List.cons false) ++ (blocks n).map (List.cons true)

theorem mem_blocks (u : W) (n : Nat) : u ∈ blocks n ↔ width u = n := by
  induction u generalizing n with
  | nil =>
    match n with
    | 0 | 1 | _+2 => simp [-Nat.add_eq_right, -Nat.right_eq_add, blocks, width]
  | cons a u ih =>
    match n with
    | 0 => cases a <;> simp [-Nat.add_eq_right, -Nat.right_eq_add, blocks, width]
    | 1 =>
      cases a with
      | false => simpa [-Nat.add_eq_right, -Nat.right_eq_add, blocks, width] using ih 0
      | true => simp [-Nat.add_eq_right, -Nat.right_eq_add, blocks, width]
    | n+2 => cases a <;> simp [-Nat.add_eq_right, -Nat.right_eq_add, blocks, width, ih]

theorem map_nodup {α β : Type} {l : List α} {f : α → β}
    (hl : l.Nodup) (hf : ∀ a b, f a = f b → a = b) : (l.map f).Nodup :=
  List.pairwise_map.mpr (hl.imp fun h e => h (hf _ _ e))

theorem nodup_blocks (n : Nat) : (blocks n).Nodup := by
  match n with
  | 0 | 1 => simp [blocks]
  | n+2 =>
    rw [blocks, List.nodup_append]
    refine ⟨map_nodup (nodup_blocks (n+1)) (fun _ _ e => (List.cons.inj e).2),
            map_nodup (nodup_blocks n) (fun _ _ e => (List.cons.inj e).2), ?_⟩
    intro u hu v hv
    obtain ⟨a, _, rfl⟩ := List.mem_map.mp hu
    obtain ⟨b, _, rfl⟩ := List.mem_map.mp hv
    intro e
    cases e

def card {α : Type} (f : Nat → List α) (n : Nat) := Int.ofNat (f n).length

theorem size_blocks (n : Nat) : (blocks n).length = fib (n+1) := by
  match n with
  | 0 | 1 => rfl
  | n+2 =>
    rw [blocks, List.length_append, List.length_map, List.length_map, size_blocks (n+1), size_blocks n]
    symm
    rw [fib]

theorem card_blocks : card blocks = T :=
  funext fun n => congrArg Int.ofNat (size_blocks n)

def singles (n : Nat) : List W := [List.replicate n false]

theorem mem_singles (u : W) (n : Nat) :
    u ∈ singles n ↔ width u = n ∧ true ∉ u := by
  induction u generalizing n with
  | nil => cases n <;> simp [-Nat.add_eq_right, -Nat.right_eq_add, singles, width, List.replicate_succ]
  | cons a u ih =>
    cases a <;> cases n <;> simp [-Nat.add_eq_right, -Nat.right_eq_add, singles, width, List.replicate_succ] at *
    exact ih _

def U : Series := fun _ => 1

theorem inverse_U : conv (minus one x) U = one := by
  funext n
  rw [conv_minus, conv_one, conv_x]
  cases n <;> rfl

theorem sum_ones (r : Nat) : sum r (fun _ => 1) = Int.ofNat r := by
  induction r with
  | zero => rfl
  | succ r ih => rw [sum_succ, ih, Int.add_comm]; rfl

theorem singles_squared (n : Nat) : conv x (conv U U) n = Int.ofNat n := by
  rw [conv_x]
  cases n with
  | zero => rfl
  | succ n => rw [shift]; exact sum_ones (n+1)

/- Finite Cartesian products, graded by total length. -/
variable {α β : Type}

theorem flat_nodup {l : List α} {f : α → List β}
    (hl : l.Nodup) (hf : ∀ a ∈ l, (f a).Nodup)
    (hd : ∀ a b y, y ∈ f a → y ∈ f b → a = b) :
    (l.flatMap f).Nodup := by
  refine List.pairwise_flatMap.mpr ⟨hf, hl.imp ?_⟩
  intro a b h x hx y hy e
  subst y
  exact h (hd _ _ _ hx hy)

def chain (f : α → List β) : List α → List β
  | [] => []
  | a :: l => f a ++ chain f l

theorem chain_eq (f : α → List β) (l : List α) : chain f l = l.flatMap f := by
  induction l with
  | nil => rfl
  | cons a l ih => rw [chain, ih, List.flatMap_cons]

def cross (l : List α) (r : List β) : List (α × β) :=
  chain (fun a => r.map (Prod.mk a)) l

theorem mem_cross (l : List α) (r : List β) (a : α) (b : β) :
    (a,b) ∈ cross l r ↔ a ∈ l ∧ b ∈ r := by
  simp [cross, chain_eq]

theorem nodup_cross {l : List α} {r : List β} (hl : l.Nodup) (hr : r.Nodup) :
    (cross l r).Nodup := by
  rw [cross, chain_eq]
  apply flat_nodup hl
  · exact fun _ _ => map_nodup hr (fun _ _ e => (Prod.mk.inj e).2)
  · intro a b y ha hb
    obtain ⟨u, _, rfl⟩ := List.mem_map.mp ha
    obtain ⟨v, _, e⟩ := List.mem_map.mp hb
    exact (Prod.mk.inj e).1.symm

theorem length_cross (l : List α) (r : List β) :
    (cross l r).length = l.length * r.length := by
  induction l with
  | nil => rw [List.length_nil, Nat.zero_mul]; rfl
  | cons a l ih =>
    change (r.map (Prod.mk a) ++ cross l r).length = (l.length+1) * r.length
    rw [List.length_append, List.length_map, ih, Nat.succ_mul, Nat.add_comm]

def pairs (f : Nat → List α) (g : Nat → List β) (n : Nat) : List (α × β) :=
  chain (fun i => cross (f i) (g (n-i))) (List.range (n+1))

theorem mem_pairs {f : Nat → List α} {g : Nat → List β}
    {a : α} {b : β} {i j : Nat} {P Q : Prop}
    (hf : ∀ t, a ∈ f t ↔ i = t ∧ P) (hg : ∀ t, b ∈ g t ↔ j = t ∧ Q) (n : Nat) :
    (a,b) ∈ pairs f g n ↔ i + j = n ∧ (P ∧ Q) := by
  simp only [pairs, chain_eq, List.mem_flatMap, List.mem_range, Nat.lt_succ_iff, mem_cross, hf, hg]
  constructor
  · rintro ⟨k, hk, ⟨rfl, hp⟩, rfl, hq⟩
    exact ⟨Nat.add_sub_of_le hk, hp, hq⟩
  · rintro ⟨rfl, hp, hq⟩
    exact ⟨i, Nat.le_add_right _ _, ⟨rfl, hp⟩, (Nat.add_sub_cancel_left _ _).symm, hq⟩

theorem nodup_range (n : Nat) : (List.range n).Nodup := by
  induction n with
  | zero => exact List.nodup_nil
  | succ n ih =>
    rw [List.range_succ_eq_map, List.nodup_cons]
    exact ⟨by simp, map_nodup ih (fun _ _ => Nat.succ.inj)⟩

theorem nodup_pairs {f : Nat → List α} {g : Nat → List β}
    (hf : ∀ i, (f i).Nodup) (hg : ∀ j, (g j).Nodup)
    (hd : ∀ i j a, a ∈ f i → a ∈ f j → i = j) (n : Nat) :
    (pairs f g n).Nodup := by
  rw [pairs, chain_eq]
  apply flat_nodup (nodup_range _)
  · exact fun _ _ => nodup_cross (hf _) (hg _)
  · rintro i j ⟨a,b⟩ ha hb
    exact hd i j a ((mem_cross _ _ _ _).mp ha).1 ((mem_cross _ _ _ _).mp hb).1

theorem flat_length (l : List α) (f : α → List β) :
    Int.ofNat (l.flatMap f).length = (l.map (fun a => Int.ofNat (f a).length)).sum := by
  induction l with
  | nil => rfl
  | cons a l ih =>
    rw [List.flatMap_cons, List.length_append, List.map_cons, List.sum_cons, ← ih]
    rfl

theorem card_pairs (f : Nat → List α) (g : Nat → List β) :
    card (pairs f g) = conv (card f) (card g) := by
  funext n
  simp only [card, pairs, chain_eq, flat_length, length_cross, conv, sum]
  rfl

def delay (f : Nat → List α) : Nat → List α
  | 0 => []
  | n+1 => f n

theorem card_delay (f : Nat → List α) : card (delay f) = shift (card f) := by
  funext n
  cases n <;> rfl

theorem nodup_delay {f : Nat → List α} (hf : ∀ n, (f n).Nodup) (n : Nat) : (delay f n).Nodup := by
  cases n with
  | zero => exact List.nodup_nil
  | succ n => exact hf n

/-- Reorder two repetition-free lists with identical membership. -/
theorem perm_ext {l r : List α} (hl : l.Nodup) (hr : r.Nodup)
    (hm : ∀ y, y ∈ l ↔ y ∈ r) : l.Perm r := by
  induction l generalizing r with
  | nil =>
    cases r with
    | nil => exact List.Perm.nil
    | cons a r => exact False.elim (List.not_mem_nil ((hm a).mpr List.mem_cons_self))
  | cons a l ih =>
    obtain ⟨s,t,rfl⟩ := List.append_of_mem ((hm a).mp List.mem_cons_self)
    have hp : (a :: (s ++ t)).Perm (s ++ a :: t) := List.perm_cons_append_cons a (.refl _)
    have h1 := List.nodup_cons.mp hl
    have h2 := List.nodup_cons.mp (hp.nodup_iff.mpr hr)
    apply List.perm_cons_append_cons a (ih h1.2 h2.2 ?_)
    intro y
    have e := (hm y).trans hp.mem_iff.symm
    rw [List.mem_cons, List.mem_cons] at e
    constructor
    · intro h
      exact (e.mp (.inr h)).resolve_left (fun eq => h1.1 (eq ▸ h))
    · intro h
      exact (e.mpr (.inr h)).resolve_left (fun eq => h2.1 (eq ▸ h))

/- B02. Joining the words and retaining the marked position is reversible. -/
def marked := delay (pairs blocks blocks)
def allS := delay (pairs singles singles)
def join (p : Pair) : W := p.1 ++ false :: p.2
def splitAtS (w : W) (i : Nat) : Pair := (w.take i, (w.drop i).tail)

theorem split_join (p : Pair) : splitAtS (join p) p.1.length = p := by
  rw [splitAtS, join, List.take_left, List.drop_left]
  rfl

theorem join_split {w v : W} {i : Nat} (h : w.drop i = false :: v) :
    join (splitAtS w i) = w ∧ (splitAtS w i).1.length = i := by
  have hi : i ≤ w.length := by
    have hlen := congrArg List.length h
    rw [List.length_drop, List.length_cons] at hlen
    exact Nat.le_of_not_lt fun hlt =>
      Nat.succ_ne_zero _ (hlen.symm.trans (Nat.sub_eq_zero_of_le (Nat.le_of_lt hlt)))
  simp only [join, splitAtS, h, List.tail_cons, List.length_take, Nat.min_eq_left hi]
  exact ⟨by rw [← h, List.take_append_drop], trivial⟩

theorem block_grade (i j : Nat) (w : W) (hi : w ∈ blocks i) (hj : w ∈ blocks j) : i = j :=
  ((mem_blocks w i).mp hi).symm.trans ((mem_blocks w j).mp hj)

theorem nodup_marked (n : Nat) : (marked n).Nodup :=
  nodup_delay (nodup_pairs nodup_blocks nodup_blocks block_grade) n

theorem nodup_allS (n : Nat) : (allS n).Nodup := by
  have hs (t : Nat) : (singles t).Nodup := by simp [singles]
  apply nodup_delay (nodup_pairs hs hs ?_) n
  intro i j w hi hj
  exact ((mem_singles w i).mp hi).1.symm.trans ((mem_singles w j).mp hj).1

theorem mem_two (u v : W) (n : Nat) :
    (u,v) ∈ pairs blocks blocks n ↔ width u + width v = n := by
  have eq (w : W) (t : Nat) : w ∈ blocks t ↔ width w = t ∧ True := by
    rw [mem_blocks, and_true]
  rw [mem_pairs (eq u) (eq v), and_true, and_true]

theorem mem_marked (u v : W) (n : Nat) :
    (u,v) ∈ marked n ↔ width u + width v + 1 = n := by
  cases n <;> simp only [marked, delay, mem_two, Nat.succ.injEq, List.not_mem_nil,
    Nat.succ_ne_zero, iff_self]

theorem width_marked (p : Pair) : width (join p) = width p.1 + width p.2 + 1 := by
  rw [join, width_append, width, Nat.add_assoc]

theorem card_marked : card marked = conv x (conv T T) := by
  rw [marked, card_delay, card_pairs, card_blocks, conv_x]

/- B03. The removed copy is exactly the all-S sublist, including both end cuts. -/
def onlyS (p : Pair) := decide (true ∉ p.1 ∧ true ∉ p.2)

theorem allS_filter (n : Nat) : ((marked n).filter onlyS).Perm (allS n) := by
  apply (perm_ext ((nodup_marked n).sublist List.filter_sublist)
    (nodup_allS n))
  rintro ⟨u,v⟩
  rw [List.mem_filter, mem_marked, onlyS, decide_eq_true_iff]
  cases n with
  | zero => simp [allS, delay]
  | succ n => rw [allS, delay, mem_pairs (mem_singles u) (mem_singles v), Nat.succ.injEq]

theorem card_allS : card allS = conv x (conv U U) := by
  rw [allS, card_delay, card_pairs, conv_x]
  rfl

theorem allS_count (n : Nat) : Int.ofNat ((marked n).filter onlyS).length = Int.ofNat n := by
  rw [(allS_filter n).length_eq]
  change card allS n = _
  rw [card_allS, singles_squared]

def base (p : Pair) : Int := if onlyS p then 1 else 2

theorem base_sum (L : List Pair) :
    (L.map base).sum = 2 * Int.ofNat L.length - Int.ofNat (L.filter onlyS).length := by
  induction L with
  | nil => rfl
  | cons p L ih =>
    rw [List.map_cons, List.sum_cons, ih, List.length_cons, base]
    have cast (n : Nat) : Int.ofNat (n+1) = Int.ofNat n + 1 := rfl
    rw [cast, Int.mul_add, Int.mul_one]
    by_cases h : onlyS p = true
    · rw [ite_eq_left h, List.filter_cons_of_pos h, List.length_cons, cast]
      have step (k : Int) : k + 2 = 1 + k + 1 := by rw [Int.add_comm 1, Int.add_assoc]; rfl
      rw [step, Int.add_sub_add_right, Int.add_sub_assoc]
    · rw [ite_eq_right h, List.filter_cons_of_neg h, Int.add_comm _ 2, Int.add_sub_assoc]

def constantPart (n : Nat) := ((marked n).map base).sum

theorem constant_coefficient (n : Nat) :
    constantPart n = 2 * conv x (conv T T) n - conv x (conv U U) n := by
  rw [constantPart, base_sum, (allS_filter n).length_eq, ← card_marked, ← card_allS]
  rfl

/- B07. Cut before the marked S at each distinct occurrence of D. -/
def push (d : Bool) (t : Triple) : Triple := (d :: t.1, t.2)
def cuts (v : W) : W → List Triple
  | [] => []
  | false :: u => (cuts v u).map (push false)
  | true :: u => ([], u, v) :: (cuts v u).map (push true)

theorem length_cuts (u v : W) : (cuts v u).length = u.count true := by
  induction u with
  | nil => rfl
  | cons d u ih => cases d <;> simp [cuts, ih]

theorem nodup_cuts (u v : W) : (cuts v u).Nodup := by
  induction u with
  | nil => exact List.nodup_nil
  | cons d u ih =>
    have h (b : Bool) : ((cuts v u).map (push b)).Nodup := by
      apply map_nodup ih
      rintro ⟨a,t⟩ ⟨c,s⟩ e
      simpa [push] using e
    cases d with
    | false => exact h false
    | true =>
      rw [cuts, List.nodup_cons]
      exact ⟨by simp [push], h true⟩

theorem mem_cuts (u v a b c : W) :
    (a,b,c) ∈ cuts v u ↔ u = a ++ true :: b ∧ v = c := by
  induction u generalizing a with
  | nil => cases a <;> simp [cuts]
  | cons d u ih =>
    cases d <;> cases a <;> simp [cuts, push, ih, eq_comm]
    all_goals exact ⟨fun h => ⟨⟨h.2, h.1.1⟩, h.1.2⟩, fun h => ⟨⟨h.1.2, h.2⟩, h.1.1⟩⟩

def triples := delay (delay (delay (pairs blocks (pairs blocks blocks))))

theorem mem_three (a b c : W) (n : Nat) :
    (a,b,c) ∈ pairs blocks (pairs blocks blocks) n ↔ width a + (width b + width c) = n := by
  have ha (i : Nat) : a ∈ blocks i ↔ width a = i ∧ True := by rw [mem_blocks, and_true]
  have hb (i : Nat) : (b,c) ∈ pairs blocks blocks i ↔ width b + width c = i ∧ True := by
    rw [mem_two, and_true]
  rw [mem_pairs ha hb, and_true, and_true]

theorem mem_triples (a b c : W) (n : Nat) :
    (a,b,c) ∈ triples n ↔ width a + (width b + width c) + 3 = n := by
  match n with
  | 0 | 1 | 2 | _+3 => simp [triples, delay, mem_three]

theorem nodup_triples (n : Nat) : (triples n).Nodup :=
  nodup_delay (nodup_delay (nodup_delay (nodup_pairs nodup_blocks
    (nodup_pairs nodup_blocks nodup_blocks block_grade) block_grade))) n

def splitD (p : Pair) := cuts p.2 p.1

theorem cut_perm (n : Nat) : ((marked n).flatMap splitD).Perm (triples n) := by
  have nd : ((marked n).flatMap splitD).Nodup := by
    apply flat_nodup (nodup_marked n) (fun _ _ => nodup_cuts _ _)
    rintro ⟨u,v⟩ ⟨s,t⟩ ⟨a,b,c⟩ h1 h2
    simp only [mem_cuts] at h1 h2
    exact Prod.ext (h1.1.trans h2.1.symm) (h1.2.trans h2.2.symm)
  apply perm_ext nd (nodup_triples n)
  rintro ⟨a,b,c⟩
  rw [List.mem_flatMap, mem_triples]
  have eq : (a ++ true :: b,c) ∈ marked n ↔ width a + (width b + width c) + 3 = n := by
    rw [mem_marked, width_append, width, Nat.add_assoc (width a) (width b+2),
      Nat.add_right_comm (width b) 2, ← Nat.add_assoc (width a) (width b+width c)]
  constructor
  · rintro ⟨⟨u,v⟩, hp, hc⟩
    obtain ⟨rfl, rfl⟩ := (mem_cuts u v a b c).mp hc
    exact eq.mp hp
  · exact fun h => ⟨(a ++ true :: b,c), eq.mpr h, (mem_cuts _ _ _ _ _).mpr ⟨rfl, rfl⟩⟩

def x3 := conv x (conv x x)
def extra (p : Pair) := Int.ofNat (p.1.count true)
def extraPart (n : Nat) := ((marked n).map extra).sum

theorem card_triples : card triples = conv x3 (conv T (conv T T)) := by
  rw [triples, card_delay, card_delay, card_delay, card_pairs, card_pairs, card_blocks,
      x3, conv_x, conv_x]
  funext n
  rw [conv_shift]
  have e (f g : Series) : conv (shift f) g = shift (conv f g) := funext (conv_shift f g)
  rw [e, conv_x]

theorem extra_coefficient (n : Nat) :
    extraPart n = conv x3 (conv T (conv T T)) n := by
  rw [← card_triples, card, ← (cut_perm n).length_eq, flat_length]
  simp only [extraPart, splitD, length_cuts]
  rfl

/- Sum the original marked weight over starts. With no D there is one representative. -/
def redBefore : W → Bool → Nat
  | [], _ => 0
  | false :: u, b => redBefore u b
  | true :: u, b => (if b then 1 else 0) + redBefore u (!b)

theorem red_pair (u : W) : redBefore u true + redBefore u false = u.count true := by
  induction u with
  | nil => rfl
  | cons d u ih =>
    cases d with
    | false => exact ih
    | true =>
      change 1 + redBefore u false + (0 + redBefore u true) = _
      rw [Nat.zero_add, Nat.add_assoc, Nat.add_comm (redBefore u false), ih, Nat.add_comm]
      simp

theorem red_empty (u : W) (h : true ∉ u) : redBefore u true = 0 := by
  have e := red_pair u
  rw [List.count_eq_zero.mpr h] at e
  exact Nat.eq_zero_of_add_eq_zero_right e

def starts (p : Pair) : List Bool := if onlyS p then [true] else [true, false]
def weight (p : Pair) (b : Bool) : Int := 1 + Int.ofNat (redBefore p.1 b)
def pathTotal (p : Pair) : Int := ((starts p).map (weight p)).sum

theorem path_decomposition (p : Pair) : pathTotal p = base p + extra p := by
  rw [pathTotal, starts, base, extra]
  by_cases h : onlyS p = true
  · have hu : true ∉ p.1 := (decide_eq_true_iff.mp h).1
    rw [ite_eq_left h, ite_eq_left h, List.count_eq_zero.mpr hu]
    simp only [List.map_cons, List.sum_cons, weight, red_empty _ hu]
    rfl
  · rw [ite_eq_right h, ite_eq_right h, ← red_pair]
    simp only [List.map_cons, List.map_nil, List.sum_cons, List.sum_nil, Int.add_zero, weight]
    rw [Int.add_assoc, Int.add_left_comm (Int.ofNat _), ← Int.add_assoc]
    rfl

def A (n : Nat) := ((marked n).map pathTotal).sum

theorem decomposition (n : Nat) : A n = constantPart n + extraPart n := by
  unfold A constantPart extraPart
  induction marked n with
  | nil => rfl
  | cons p L ih =>
    simp only [List.map_cons, List.sum_cons, path_decomposition, ih]
    rw [Int.add_assoc, Int.add_left_comm (extra p), ← Int.add_assoc]

/-- [x^n]A = [x^n](2xT² - xU² + x³T³), T = 1/(1-x-x²), U = 1/(1-x). -/
theorem coefficient (n : Nat) :
    A n = 2 * conv x (conv T T) n - conv x (conv U U) n + conv x3 (conv T (conv T T)) n := by
  rw [decomposition, constant_coefficient, extra_coefficient]

theorem A_series : A = plus (minus (fun n => 2 * conv x (conv T T) n) (conv x (conv U U)))
    (conv x3 (conv T (conv T T))) := funext coefficient

theorem coefficient_shifted (n : Nat) :
    A n = 2 * shift (conv T T) n - Int.ofNat n + shift (shift (shift (conv T (conv T T)))) n := by
  rw [coefficient, singles_squared, conv_x, x3, conv_x, conv_x]
  have e (f g : Series) : conv (shift f) g = shift (conv f g) := funext (conv_shift f g)
  rw [e, e, conv_x]

end MarkedSeries
theorem MarkedSeries.first_eight :
    (List.range 8).map MarkedSeries.A = [0,1,2,8,19,44,92,186] := by
  decide +kernel

#print axioms MarkedSeries.inverse_U
#print axioms MarkedSeries.mem_blocks
#print axioms MarkedSeries.nodup_blocks
#print axioms MarkedSeries.split_join
#print axioms MarkedSeries.join_split
#print axioms MarkedSeries.mem_marked
#print axioms MarkedSeries.nodup_marked
#print axioms MarkedSeries.card_marked
#print axioms MarkedSeries.allS_count
#print axioms MarkedSeries.constant_coefficient
#print axioms MarkedSeries.cut_perm
#print axioms MarkedSeries.extra_coefficient
#print axioms MarkedSeries.path_decomposition
#print axioms MarkedSeries.coefficient
#print axioms MarkedSeries.A_series
#print axioms MarkedSeries.coefficient_shifted
#print axioms MarkedSeries.first_eight
