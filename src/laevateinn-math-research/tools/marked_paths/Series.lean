/- B01. Formal integer series indexed by degree. Every sum is finite. -/
namespace B01

abbrev Series := Nat → Int

def sum (r : Nat) (f : Nat → Int) : Int :=
  ((List.range r).map f).sum

theorem sum_succ (r : Nat) (f : Nat → Int) :
    sum (r + 1) f = f 0 + sum r (fun i => f (i+1)) := by
  simp only [sum, List.range_succ_eq_map (n := r), List.map_cons, List.sum_cons,
    List.map_map, Function.comp_def]

theorem sum_add (r : Nat) (f g : Nat → Int) :
    sum r (fun i => f i + g i) = sum r f + sum r g := by
  induction r generalizing f g with
  | zero => rfl
  | succ r ih =>
    rw [sum_succ, sum_succ r f, sum_succ r g, ih (fun i => f (i+1)) (fun i => g (i+1))]
    rw [Int.add_assoc, Int.add_left_comm (g 0), ← Int.add_assoc]

theorem sum_zero (r : Nat) : sum r (fun _ => 0) = 0 := by
  induction r with
  | zero => rfl
  | succ r ih => rw [sum_succ, ih, Int.zero_add]

/-- The Cauchy product, including both endpoints 0 and n. -/
def conv (a b : Series) (n : Nat) : Int :=
  sum (n+1) (fun i => a i * b (n-i))

def one : Series
  | 0 => 1
  | _+1 => 0

def shift (b : Series) : Series
  | 0 => 0
  | n+1 => b n

def x := shift one
def plus (a b : Series) : Series := fun n => a n + b n
def minus (a b : Series) : Series := fun n => a n - b n
def letter := plus x (conv x x)
def denom := minus (minus one x) (conv x x)

theorem conv_succ (a b : Series) (n : Nat) :
    conv a b (n+1) = a 0 * b (n+1) + conv (fun i => a (i+1)) b n := by
  unfold conv
  rw [sum_succ]
  simp only [Nat.sub_zero, Nat.succ_sub_succ]

theorem conv_one (b : Series) (n : Nat) : conv one b n = b n := by
  unfold conv
  rw [sum_succ]
  simp only [one, Nat.sub_zero, Int.one_mul, Int.zero_mul, sum_zero, Int.add_zero]

theorem conv_shift (a b : Series) (n : Nat) : conv (shift a) b n = shift (conv a b) n := by
  cases n with
  | zero => simp [conv, sum, shift]
  | succ n => rw [conv_succ, shift, Int.zero_mul, Int.zero_add, shift]; rfl

theorem conv_x (b : Series) : conv x b = shift b := by
  funext n
  rw [x, conv_shift, show conv one b = b from funext (conv_one b)]

theorem conv_plus (a b c : Series) (n : Nat) :
    conv (plus a b) c n = conv a c n + conv b c n := by
  simp only [conv, plus, Int.add_mul]
  exact sum_add _ (fun i => a i * c (n-i)) (fun i => b i * c (n-i))

theorem conv_minus (a b c : Series) (n : Nat) :
    conv (minus a b) c n = conv a c n - conv b c n := by
  have h : plus (minus a b) b = a := by
    funext i
    exact Int.sub_add_cancel _ _
  have e := conv_plus (minus a b) b c n
  rw [h] at e
  rw [e, Int.add_sub_cancel]

theorem conv_letter (b : Series) (n : Nat) :
    conv letter b n = shift b n + shift (shift b) n := by
  rw [letter, conv_plus, conv_x x, conv_shift, conv_x]

theorem conv_denom (b : Series) (n : Nat) :
    conv denom b n = b n - shift b n - shift (shift b) n := by
  rw [denom, conv_minus, conv_minus, conv_one, conv_x x, conv_shift, conv_x]

def power (a : Series) : Nat → Series
  | 0 => one
  | m+1 => conv a (power a m)

def partialSum (N : Nat) (n : Nat) : Int :=
  sum (N+1) (fun m => power letter m n)

def fib : Nat → Nat
  | 0 => 0
  | 1 => 1
  | n+2 => fib (n+1) + fib n

def T (n : Nat) : Int := Int.ofNat (fib (n+1))

theorem T_rec (n : Nat) : T (n+2) = T (n+1) + T n := by
  unfold T
  rw [fib]
  rfl

theorem inverse : conv denom T = one := by
  funext n
  rw [conv_denom]
  match n with
  | 0 | 1 => rfl
  | n+2 =>
    rw [T_rec, shift, shift, shift, one]
    rw [Int.add_comm, Int.add_sub_cancel, Int.sub_self]

theorem sum_shift (r : Nat) (f : Nat → Series) (n : Nat) :
    sum r (fun i => shift (f i) n) = shift (fun d => sum r (fun i => f i d)) n := by
  cases n with
  | zero => exact sum_zero r
  | succ _ => rfl

theorem partial_step (N n : Nat) :
    partialSum (N+1) n = one n + (shift (partialSum N) n + shift (shift (partialSum N)) n) := by
  unfold partialSum
  rw [sum_succ]
  simp only [power, conv_letter]
  rw [sum_add _ (fun m => shift (power letter m) n) (fun m => shift (shift (power letter m)) n)]
  rw [sum_shift _ (power letter), sum_shift _ (fun m => shift (power letter m))]
  simp only [sum_shift _ (power letter)]

/-- Every cutoff N ≥ n already gives the coefficient of x^n in the infinite sum. -/
theorem stable (n N : Nat) (h : n ≤ N) : partialSum N n = T n := by
  induction N generalizing n with
  | zero =>
    have := Nat.eq_zero_of_le_zero h
    subst n
    rfl
  | succ N ih =>
    rw [partial_step]
    match n with
    | 0 => rw [shift, shift]; rfl
    | 1 => rw [one, shift, shift, shift, ih 0 (Nat.zero_le _)]; rfl
    | n+2 =>
      have h' := Nat.le_of_succ_le_succ h
      rw [one, shift, shift, shift, Int.zero_add, ih (n+1) h', ih n (Nat.le_of_succ_le h'), T_rec]

def geometric (n : Nat) := partialSum n n

theorem geometric_eq_T : geometric = T :=
  funext fun n => stable n n (Nat.le_refl n)

theorem geometric_inverse : conv denom geometric = one := by
  rw [geometric_eq_T, inverse]

/- Words of m letters, before coloring. The exponent is total length, not letter count. -/
inductive Step where
  | S | D
open Step

abbrev Word := List Step

def span : Word → Nat
  | [] => 0
  | S :: w => span w + 1
  | D :: w => span w + 2

def words : Nat → List Word
  | 0 => [[]]
  | m+1 => (words m).map (List.cons S) ++ (words m).map (List.cons D)

theorem mem_words (w : Word) (m : Nat) : w ∈ words m ↔ w.length = m := by
  induction m generalizing w with
  | zero => rw [words, List.mem_singleton, List.length_eq_zero_iff]
  | succ m ih =>
    rw [words, List.mem_append, List.mem_map, List.mem_map]
    constructor
    · rintro (⟨u, hu, rfl⟩ | ⟨u, hu, rfl⟩)
      all_goals exact congrArg Nat.succ ((ih u).mp hu)
    · intro h
      cases w with
      | nil => cases h
      | cons a u =>
        have hu := (ih u).mpr (Nat.succ.inj h)
        cases a with
        | S => exact Or.inl ⟨u, hu, rfl⟩
        | D => exact Or.inr ⟨u, hu, rfl⟩

theorem nodup_words (m : Nat) : (words m).Nodup := by
  induction m with
  | zero => simp [words]
  | succ m ih =>
    rw [words, List.nodup_append]
    refine ⟨?_, ?_, ?_⟩
    · exact List.pairwise_map.mpr (ih.imp fun h e => h (List.cons.inj e).2)
    · exact List.pairwise_map.mpr (ih.imp fun h e => h (List.cons.inj e).2)
    · intro u hu v hv
      obtain ⟨a, _, rfl⟩ := List.mem_map.mp hu
      obtain ⟨b, _, rfl⟩ := List.mem_map.mp hv
      intro e
      cases e

theorem length_le_span (w : Word) : w.length ≤ span w := by
  induction w with
  | nil => exact Nat.le_refl 0
  | cons a w ih =>
    cases a with
    | S => exact Nat.succ_le_succ ih
    | D => exact Nat.le_succ_of_le (Nat.succ_le_succ ih)

def count (L : List Word) (n : Nat) : Int :=
  Int.ofNat (L.countP (fun w => span w == n))

theorem countP_zero {p : Word → Bool} {L : List Word}
    (h : ∀ w ∈ L, ¬ p w = true) : L.countP p = 0 := by
  induction L with
  | nil => rfl
  | cons u L ih =>
    have hu := h u List.mem_cons_self
    have hL := ih fun w hw => h w (List.mem_cons_of_mem _ hw)
    rw [List.countP_cons, ite_eq_right hu, hL]

theorem count_S (L : List Word) (n : Nat) :
    count (L.map (List.cons S)) n = shift (count L) n := by
  unfold count
  rw [List.countP_map]
  match n with
  | 0 =>
    rw [countP_zero (by intros; simp [span])]
    rfl
  | n+1 =>
    rw [shift]
    rfl

theorem count_D (L : List Word) (n : Nat) :
    count (L.map (List.cons D)) n = shift (shift (count L)) n := by
  unfold count
  rw [List.countP_map]
  match n with
  | 0 | 1 =>
    rw [countP_zero (by intros; simp [span])]
    rfl
  | n+2 =>
    rw [shift, shift]
    rfl

theorem count_append (L R : List Word) (n : Nat) :
    count (L ++ R) n = count L n + count R n := by
  unfold count
  rw [List.countP_append]
  rfl

/-- [x^n](x+x²)^m counts exactly the m-letter words of total length n. -/
theorem power_counts (m : Nat) : power letter m = count (words m) := by
  induction m with
  | zero =>
    funext n
    cases n <;> rfl
  | succ m ih =>
    funext n
    rw [power, conv_letter, ih, words, count_append, count_S, count_D]

theorem power_vanishes (n m : Nat) (h : n < m) : power letter m n = 0 := by
  rw [power_counts, count]
  have hz : (words m).countP (fun w => span w == n) = 0 := by
    apply countP_zero
    intro w hw he
    have hw' := (mem_words w m).mp hw
    have he' : span w = n := Nat.eq_of_beq_eq_true he
    have hle := length_le_span w
    rw [hw', he'] at hle
    exact Nat.not_le_of_lt h hle
  rw [hz]
  rfl

theorem word_count (n : Nat) :
    sum (n+1) (fun m => count (words m) n) = Int.ofNat (fib (n+1)) := by
  have h := stable n n (Nat.le_refl n)
  unfold partialSum T at h
  simp only [power_counts] at h
  exact h

end B01

#print axioms B01.mem_words
#print axioms B01.nodup_words
#print axioms B01.power_counts
#print axioms B01.power_vanishes
#print axioms B01.word_count
#print axioms B01.stable
#print axioms B01.geometric_eq_T
#print axioms B01.inverse
#print axioms B01.geometric_inverse
